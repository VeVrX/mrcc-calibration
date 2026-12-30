package com.mazda.mrccdiag;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Raw Bluetooth Classic SPP transport for OBDLink MX / MX+ / LX / ELM327 adapters,
 * with synchronized command execution, ISO-TP multi-frame reassembly, and full raw TX/RX logging.
 */
public class ObdLinkClient {

    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    public interface LogSink {
        void log(String line);
    }

    private final LogSink logSink;
    private final Object ioLock = new Object();

    private BluetoothSocket socket;
    private InputStream in;
    private OutputStream out;
    private volatile boolean connected = false;
    private String currentTxId = "";
    private String currentRxId = "";

    public ObdLinkClient(LogSink logSink) {
        this.logSink = logSink;
    }

    public boolean isConnected() {
        return connected && socket != null && socket.isConnected();
    }

    public void connect(BluetoothDevice device) throws IOException {
        disconnect();
        log("Connecting BT SPP to " + device.getName() + " [" + device.getAddress() + "]...");
        BluetoothSocket sock = null;
        try {
            sock = device.createRfcommSocketToServiceRecord(SPP_UUID);
            sock.connect();
        } catch (IOException primary) {
            log("Standard RFCOMM connect failed (" + primary.getMessage() + "), trying insecure RFCOMM...");
            if (sock != null) {
                try { sock.close(); } catch (IOException ignored) {}
            }
            sock = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            sock.connect();
        }
        synchronized (ioLock) {
            this.socket = sock;
            this.in = sock.getInputStream();
            this.out = sock.getOutputStream();
            this.connected = true;
            this.currentTxId = "";
            this.currentRxId = "";
        }
        log("Bluetooth SPP socket connected.");
        initAdapter();
    }

    public void disconnect() {
        synchronized (ioLock) {
            connected = false;
            currentTxId = "";
            currentRxId = "";
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
                in = null;
            }
            if (out != null) {
                try { out.close(); } catch (IOException ignored) {}
                out = null;
            }
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
                socket = null;
            }
        }
    }

    private void initAdapter() throws IOException {
        // Drain any leftover bytes
        drainInput();
        sendRaw("ATZ", 3000);
        sleepQuiet(300);
        sendRaw("ATE0", 1500);     // Echo off
        sendRaw("ATI", 1500);      // ELM ID
        sendRaw("STI", 1500);      // STN / OBDLink firmware ID (expected on OBDLink MX)
        sendRaw("ATL0", 1500);     // Linefeeds off
        sendRaw("ATS1", 1500);     // Spaces on (clearer raw logging & parsing)
        sendRaw("ATH1", 1500);     // Headers on (shows exact CAN IDs like 76C)
        sendRaw("ATAL", 1500);     // Allow long messages (>7 bytes)
        sendRaw("ATCAF1", 1500);   // CAN Auto Formatting ON (handles ISO-TP FC automatically)
        sendRaw("ATSP6", 1500);    // ISO 15765-4 CAN 11-bit 500 kbps (Mazda HS-CAN)
        sendRaw("ATST96", 1500);   // ~600 ms response timeout (0x96 * 4ms)
        sendRaw("ATRV", 1500);     // Adapter supply voltage
    }

    public void selectModule(String txIdHex, String rxIdHex) throws IOException {
        String tx = txIdHex.toUpperCase(Locale.US);
        String rx = rxIdHex.toUpperCase(Locale.US);
        synchronized (ioLock) {
            if (tx.equals(currentTxId) && rx.equals(currentRxId)) {
                return;
            }
            sendRawLocked("ATSH" + tx, 1500);
            sendRawLocked("ATCRA" + rx, 1500);
            // Configure ISO-TP Flow Control for multi-frame reads (DIDs, DTCs, snapshots)
            sendRawLocked("ATFCSH" + tx, 1500);
            sendRawLocked("ATFCSD300000", 1500);
            sendRawLocked("ATFCSM1", 1500);
            currentTxId = tx;
            currentRxId = rx;
        }
    }

    public void clearFilter() throws IOException {
        synchronized (ioLock) {
            sendRawLocked("ATAR", 1500);
            currentTxId = "";
            currentRxId = "";
        }
    }

    public String sendRaw(String cmd, int timeoutMs) throws IOException {
        synchronized (ioLock) {
            return sendRawLocked(cmd, timeoutMs);
        }
    }

    private String sendRawLocked(String cmd, int timeoutMs) throws IOException {
        if (!isConnected()) {
            throw new IOException("Adapter not connected");
        }
        String clean = cmd.trim().toUpperCase(Locale.US);
        drainInput();
        log("TX >> " + clean);
        out.write((clean + "\r").getBytes(StandardCharsets.US_ASCII));
        out.flush();

        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[512];
        while (System.currentTimeMillis() < deadline) {
            int avail = in.available();
            if (avail > 0) {
                int n = in.read(buf, 0, Math.min(avail, buf.length));
                if (n < 0) {
                    throw new IOException("Bluetooth stream closed");
                }
                for (int i = 0; i < n; i++) {
                    char c = (char) (buf[i] & 0xFF);
                    if (c == '>') {
                        String resp = normalizeResponse(sb.toString());
                        log("RX << " + resp.replace("\n", " | "));
                        return resp;
                    }
                    if (c != '\0') {
                        sb.append(c);
                    }
                }
            } else {
                sleepQuiet(10);
            }
        }
        String partial = normalizeResponse(sb.toString());
        log("RX << [TIMEOUT " + timeoutMs + "ms] " + partial.replace("\n", " | "));
        return partial;
    }

    /**
     * Send a UDS request (hex string like "22 D1 11" or "31 01 30 21") to the currently selected module
     * and parse the ISO-TP response payload bytes from rxIdHex.
     * Automatically handles NRC 0x78 (ResponsePending) if adapter returns it.
     */
    public UdsResponse sendUds(String txId, String rxId, String hexPayload, int timeoutMs) throws IOException {
        selectModule(txId, rxId);
        String compact = hexPayload.replaceAll("\\s+", "").toUpperCase(Locale.US);
        String raw = sendRaw(compact, timeoutMs);
        return parseIsoTpResponse(raw, rxId.toUpperCase(Locale.US));
    }

    /**
     * Send TesterPresent 3E 80 (suppressPosRspMsgIndicationBit = 1) safely under ioLock.
     * On ELM/STN, "3E 80" with ATST05 or short timeout won't block long because ECU suppresses positive reply.
     */
    public void sendTesterPresentQuiet(String txId, String rxId) throws IOException {
        synchronized (ioLock) {
            if (!isConnected()) return;
            selectModule(txId, rxId);
            // Send "3E 80 0" (trailing 0 = expect 0 responses on ELM327/STN) -> returns immediately without waiting for timeout
            sendRawLocked("3E 80 0", 800);
        }
    }

    public static UdsResponse parseIsoTpResponse(String raw, String expectedRxId) {
        if (raw == null || raw.isEmpty()) {
            return UdsResponse.error("EMPTY", raw);
        }
        String upper = raw.toUpperCase(Locale.US);
        if (upper.contains("NO DATA")) return UdsResponse.error("NO DATA", raw);
        if (upper.contains("UNABLE TO CONNECT")) return UdsResponse.error("UNABLE TO CONNECT", raw);
        if (upper.contains("CAN ERROR")) return UdsResponse.error("CAN ERROR", raw);
        if (upper.contains("BUS INIT") && upper.contains("ERROR")) return UdsResponse.error("BUS ERROR", raw);
        if (upper.contains("STOPPED")) return UdsResponse.error("STOPPED", raw);

        String[] lines = raw.split("\n");
        List<byte[]> frames = new ArrayList<>();
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("SEARCHING") || t.equals("OK") || t.equals("?")) continue;
            String[] toks = t.split("\\s+");
            if (toks.length < 2) continue;
            // With ATH1 & ATCAF1 on ELM327/STN:
            // Single frame: "76C 04 62 D1 11 7B"  OR  "76C 62 D1 11 7B" (with ATCAF1, ELM strips PCI on SF/MF or shows "00E" length line!)
            // Wait: With ATH1 + ATCAF1 on ELM327/STN:
            //   Single frame: "76C 04 62 D1 11 7B" (Wait: ELM327 with ATH1+ATCAF1 INCLUDES the PCI byte!)
            //   Multi-frame:  "76C 10 14 62 F1 90 ..." then "76C 21 ..." then "76C 22 ..."
            //   Let's check first token == expectedRxId (3 hex chars)
            if (expectedRxId != null && !expectedRxId.isEmpty() && !toks[0].equalsIgnoreCase(expectedRxId)) {
                continue;
            }
            byte[] b = new byte[toks.length - 1];
            boolean ok = true;
            for (int i = 1; i < toks.length; i++) {
                if (toks[i].length() != 2) { ok = false; break; }
                try {
                    b[i - 1] = (byte) Integer.parseInt(toks[i], 16);
                } catch (NumberFormatException e) {
                    ok = false; break;
                }
            }
            if (ok && b.length > 0) {
                frames.add(b);
            }
        }

        if (frames.isEmpty()) {
            return UdsResponse.error("NO_MATCHING_FRAMES", raw);
        }

        // Skip any intermediate NRC 0x78 (ResponsePending) frames (SF: 03 7F <sid> 78)
        int startIdx = 0;
        while (startIdx < frames.size() - 1) {
            byte[] f = frames.get(startIdx);
            if (f.length >= 4 && (f[0] & 0xF0) == 0x00 && (f[1] & 0xFF) == 0x7F && (f[3] & 0xFF) == 0x78) {
                startIdx++;
            } else {
                break;
            }
        }

        byte[] first = frames.get(startIdx);
        int pciType = (first[0] & 0xF0) >> 4;
        byte[] payload;

        if (pciType == 0x0) {
            // Single Frame
            int len = first[0] & 0x0F;
            int avail = Math.min(len, first.length - 1);
            payload = Arrays.copyOfRange(first, 1, 1 + avail);
        } else if (pciType == 0x1) {
            // First Frame + Consecutive Frames
            if (first.length < 2) return UdsResponse.error("BAD_FF", raw);
            int totalLen = ((first[0] & 0x0F) << 8) | (first[1] & 0xFF);
            byte[] acc = new byte[totalLen];
            int pos = 0;
            int c0 = Math.min(first.length - 2, totalLen);
            System.arraycopy(first, 2, acc, 0, c0);
            pos += c0;
            for (int i = startIdx + 1; i < frames.size() && pos < totalLen; i++) {
                byte[] cf = frames.get(i);
                if (cf.length > 1 && ((cf[0] & 0xF0) == 0x20)) {
                    int take = Math.min(cf.length - 1, totalLen - pos);
                    System.arraycopy(cf, 1, acc, pos, take);
                    pos += take;
                }
            }
            payload = Arrays.copyOf(acc, pos);
        } else {
            // Fallback if adapter stripped PCI
            payload = first;
        }

        return UdsResponse.fromPayload(payload, raw);
    }

    private void drainInput() {
        try {
            if (in == null) return;
            byte[] trash = new byte[256];
            while (in.available() > 0) {
                int n = in.read(trash);
                if (n <= 0) break;
            }
        } catch (IOException ignored) {}
    }

    private static String normalizeResponse(String s) {
        return s.replace("\r\n", "\n").replace("\r", "\n").trim();
    }

    private void log(String msg) {
        if (logSink != null) logSink.log(msg);
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
