package com.mazda.mrccdiag;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Exact Mazda IDS / FORScan diagnostic procedures for SBS/MRCC (0x764 / 0x76C)
 * and related HS-CAN modules.
 */
public class MrccProcedures {

    public static final String MRCC_TX = "764";
    public static final String MRCC_RX = "76C";

    public static class ModuleDef {
        public final String name;
        public final String tx;
        public final String rx;
        public ModuleDef(String name, String tx, String rx) {
            this.name = name;
            this.tx = tx;
            this.rx = rx;
        }
    }

    public static final ModuleDef[] HSCAN_MODULES = new ModuleDef[] {
        new ModuleDef("SBS/MRCC", "764", "76C"),
        new ModuleDef("ABS/DSC",  "760", "768"),
        new ModuleDef("FSC",      "706", "70E"),
        new ModuleDef("PCM",      "7E0", "7E8"),
        new ModuleDef("TCM",      "7E1", "7E9"),
        new ModuleDef("IC",       "720", "728"),
        new ModuleDef("BCM",      "726", "72E"),
        new ModuleDef("EPS",      "730", "738"),
        new ModuleDef("SSU/RKE",  "731", "739"),
        new ModuleDef("RCM/SAS",  "737", "73F"),
    };

    public interface UiCallback {
        void log(String msg);
        void setSummary(String summary);
    }

    private final ObdLinkClient obd;
    private final UiCallback ui;
    private volatile boolean cancelled = false;

    public MrccProcedures(ObdLinkClient obd, UiCallback ui) {
        this.obd = obd;
        this.ui = ui;
    }

    public void cancel() {
        cancelled = true;
    }

    public void resetCancel() {
        cancelled = false;
    }

    /**
     * Full Conditions & Blocking-Faults Check:
     * 1. Adapter voltage (ATRV)
     * 2. PCM OBD-II RPM & Vehicle Speed (verify KOEO: RPM=0, VSS=0)
     * 3. SBS/MRCC (0x764) identity DIDs, VPWR (0xD111), Status Word (0xDCE0), Power Mode (0xDD06),
     *    IC_VPWR (0xDD02), Radar Live Target DIDs (0xDC74..0xDC77)
     * 4. SBS/MRCC DTCs (19 02 FF) + Freeze-Frame/Snapshot (19 04 5A 67 78 FF) + ExtData (19 06 5A 67 78 FF)
     * 5. All related HS-CAN modules DTCs (19 02 8F) to catch blocking ABS/DSC/FSC/PCM/IC/SAS faults
     */
    public void runCheckConditions() throws IOException {
        resetCancel();
        StringBuilder summary = new StringBuilder();
        ui.log("========== CHECK CONDITIONS & SCAN ==========");

        // 1. Adapter voltage
        String vbatStr = obd.sendRaw("ATRV", 1500);
        summary.append("Adapter VBAT: ").append(vbatStr).append("\n");

        // 2. Check PCM RPM & Speed (01 0C, 01 0D) to confirm KOEO
        ui.log("--- Checking PCM RPM & Speed (KOEO verification) ---");
        UdsResponse rRpm = obd.sendUds("7E0", "7E8", "01 0C", 1500);
        if (rRpm.ok && rRpm.sid == 0x41 && rRpm.payload.length >= 4) {
            int rawRpm = ((rRpm.payload[2] & 0xFF) << 8) | (rRpm.payload[3] & 0xFF);
            double rpm = rawRpm / 4.0;
            String tag = (rpm == 0.0) ? "OK (KOEO)" : "FAIL (ENGINE RUNNING!)";
            ui.log(String.format(Locale.US, "PCM RPM = %.1f -> %s", rpm, tag));
            summary.append(String.format(Locale.US, "Engine RPM: %.0f [%s]\n", rpm, tag));
        } else {
            ui.log("PCM RPM read failed: " + (rRpm.error != null ? rRpm.error : rRpm.payloadHex()));
            summary.append("Engine RPM: N/A\n");
        }

        UdsResponse rSpd = obd.sendUds("7E0", "7E8", "01 0D", 1500);
        if (rSpd.ok && rSpd.sid == 0x41 && rSpd.payload.length >= 3) {
            int kph = rSpd.payload[2] & 0xFF;
            String tag = (kph == 0) ? "OK" : "FAIL (MOVING!)";
            ui.log("PCM Speed = " + kph + " km/h -> " + tag);
            summary.append("Speed: ").append(kph).append(" km/h [").append(tag).append("]\n");
        }

        // 3. SBS/MRCC (0x764) Identification & Live DIDs
        ui.log("--- Reading SBS/MRCC (0x764) Identity & Status DIDs ---");
        readAsciiDid("SW Part (F188)", "F188", summary);
        readAsciiDid("HW Part (F113)", "F113", summary);
        readAsciiDid("HW Core (F111)", "F111", null);
        readAsciiDid("VIN (F190)",     "F190", summary);
        readAsciiDid("Serial (F18C)",  "F18C", null);

        // VPWR (0xD111 -> raw / 10.0 V)
        UdsResponse rVpwr = obd.sendUds(MRCC_TX, MRCC_RX, "22 D1 11", 1500);
        if (rVpwr.ok && rVpwr.sid == 0x62 && rVpwr.payload.length >= 4) {
            int raw = rVpwr.payload[3] & 0xFF;
            double v = raw / 10.0;
            String vTag = (v >= 11.5 && v <= 15.5) ? "OK" : "OUT OF RANGE!";
            ui.log(String.format(Locale.US, "SBS/MRCC VPWR (D111) = %.1f V (raw 0x%02X) [%s]", v, raw, vTag));
            summary.append(String.format(Locale.US, "MRCC VPWR: %.1f V [%s]\n", v, vTag));
        } else {
            ui.log("SBS/MRCC VPWR (D111): " + formatErr(rVpwr));
        }

        // IC_VPWR (0xDD02 -> raw / 4.0 V)
        UdsResponse rIcV = obd.sendUds(MRCC_TX, MRCC_RX, "22 DD 02", 1500);
        if (rIcV.ok && rIcV.sid == 0x62 && rIcV.payload.length >= 4) {
            int raw = rIcV.payload[3] & 0xFF;
            ui.log(String.format(Locale.US, "SBS/MRCC IC_VPWR (DD02) = %.2f V (raw 0x%02X)", raw / 4.0, raw));
        } else {
            ui.log("SBS/MRCC IC_VPWR (DD02): " + formatErr(rIcV));
        }

        // PWR_MODE (0xDD06, bits 0..4)
        UdsResponse rPwr = obd.sendUds(MRCC_TX, MRCC_RX, "22 DD 06", 1500);
        if (rPwr.ok && rPwr.sid == 0x62 && rPwr.payload.length >= 4) {
            int raw = rPwr.payload[3] & 0xFF;
            ui.log(String.format(Locale.US, "SBS/MRCC PWR_MODE (DD06) = 0x%02X (mode=%d)", raw, raw & 0x1F));
            summary.append(String.format(Locale.US, "MRCC PWR_MODE: 0x%02X\n", raw));
        } else {
            ui.log("SBS/MRCC PWR_MODE (DD06): " + formatErr(rPwr));
        }

        // Status word DCE0 (2 bytes: VSS[1:0], RPM[3:2], APP[5:4], SHIFT[7:6], ECT[9:8], CFG[15:14])
        UdsResponse rDce0 = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC E0", 1500);
        if (rDce0.ok && rDce0.sid == 0x62 && rDce0.payload.length >= 5) {
            int w = ((rDce0.payload[3] & 0xFF) << 8) | (rDce0.payload[4] & 0xFF);
            int vssSt   = (w >> 0) & 3;
            int rpmSt   = (w >> 2) & 3;
            int appSt   = (w >> 4) & 3;
            int shiftSt = (w >> 6) & 3;
            int ectSt   = (w >> 8) & 3;
            int cfgSt   = (w >> 14) & 3;
            String dec = String.format(Locale.US,
                    "DCE0=0x%04X (VSS=%d RPM=%d APP=%d SHIFT=%d ECT=%d CFG=%d)",
                    w, vssSt, rpmSt, appSt, shiftSt, ectSt, cfgSt);
            ui.log("SBS/MRCC Status: " + dec);
            summary.append(dec).append("\n");
        } else {
            ui.log("SBS/MRCC Status (DCE0): " + formatErr(rDce0));
        }

        // Radar target live DIDs (DC74..DC77)
        readRadarLiveDids();

        // 4. SBS/MRCC DTCs + Snapshot + Extended Data for C1A67-78
        ui.log("--- Reading SBS/MRCC (0x764) DTCs (19 02 FF) ---");
        List<String> mrccDtcs = readModuleDtcs(MRCC_TX, MRCC_RX, "FF");
        summary.append("SBS/MRCC DTCs: ").append(mrccDtcs.isEmpty() ? "NONE" : String.join(", ", mrccDtcs)).append("\n");

        // Try Snapshot & Extended Data for C1A67-78 (0x5A 0x67 0x78)
        ui.log("--- Reading C1A67-78 Snapshot (19 04 5A 67 78 FF) & ExtData (19 06 5A 67 78 FF) ---");
        UdsResponse snap = obd.sendUds(MRCC_TX, MRCC_RX, "19 04 5A 67 78 FF", 2500);
        ui.log("Snapshot 19 04: " + (snap.ok ? snap.payloadHex() : formatErr(snap)));
        UdsResponse ext = obd.sendUds(MRCC_TX, MRCC_RX, "19 06 5A 67 78 FF", 2500);
        ui.log("ExtData  19 06: " + (ext.ok ? ext.payloadHex() : formatErr(ext)));

        // 5. Scan ALL related HS-CAN modules for blocking DTCs
        ui.log("--- Scanning Related HS-CAN Modules for Blocking DTCs (19 02 8F) ---");
        List<String> otherFaults = new ArrayList<>();
        for (ModuleDef m : HSCAN_MODULES) {
            if (cancelled) { ui.log("Scan cancelled."); break; }
            if (m.tx.equals(MRCC_TX)) continue;
            ui.log("Scanning " + m.name + " (" + m.tx + "/" + m.rx + ")...");
            List<String> dtcs = readModuleDtcs(m.tx, m.rx, "8F");
            if (!dtcs.isEmpty()) {
                otherFaults.add(m.name + ": " + String.join(", ", dtcs));
            }
        }
        if (otherFaults.isEmpty()) {
            summary.append("Other HS-CAN DTCs: NONE\n");
        } else {
            summary.append("Other HS-CAN DTCs:\n");
            for (String f : otherFaults) summary.append("  ").append(f).append("\n");
        }

        // Return focus to SBS/MRCC
        obd.selectModule(MRCC_TX, MRCC_RX);
        ui.log("========== CHECK COMPLETE ==========");
        ui.setSummary(summary.toString().trim());
    }

    private void readAsciiDid(String label, String didHex, StringBuilder summary) throws IOException {
        UdsResponse r = obd.sendUds(MRCC_TX, MRCC_RX, "22 " + didHex.substring(0, 2) + " " + didHex.substring(2), 2000);
        if (r.ok && r.sid == 0x62 && r.payload.length > 3) {
            String txt = UdsResponse.toPrintableAscii(r.payload, 3);
            ui.log(label + " = \"" + txt + "\" [" + r.payloadHex() + "]");
            if (summary != null) summary.append(label).append(": ").append(txt).append("\n");
        } else {
            ui.log(label + ": " + formatErr(r));
        }
    }

    private void readRadarLiveDids() throws IOException {
        UdsResponse rDist = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 74", 1500);
        if (rDist.ok && rDist.sid == 0x62 && rDist.payload.length >= 5) {
            int raw = ((rDist.payload[3] & 0xFF) << 8) | (rDist.payload[4] & 0xFF);
            ui.log(String.format(Locale.US, "TGT_DIST (DC74) = %.1f m (raw 0x%04X)", raw / 10.0, raw));
        } else {
            ui.log("TGT_DIST (DC74): " + formatErr(rDist));
        }
        UdsResponse rVel = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 75", 1500);
        if (rVel.ok && rVel.sid == 0x62 && rVel.payload.length >= 5) {
            short raw = (short) (((rVel.payload[3] & 0xFF) << 8) | (rVel.payload[4] & 0xFF));
            ui.log(String.format(Locale.US, "TGT_VEL (DC75) = %.2f (raw %d / 0x%04X)", raw / 100.0, raw, raw & 0xFFFF));
        } else {
            ui.log("TGT_VEL (DC75): " + formatErr(rVel));
        }
        UdsResponse rAngR = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 76", 1500);
        if (rAngR.ok && rAngR.sid == 0x62 && rAngR.payload.length >= 4) {
            byte raw = rAngR.payload[3];
            ui.log(String.format(Locale.US, "TGT_ANG_RAW (DC76) = %.1f deg (raw %d / 0x%02X)", raw / 10.0, raw, raw & 0xFF));
        } else {
            ui.log("TGT_ANG_RAW (DC76): " + formatErr(rAngR));
        }
        UdsResponse rAngC = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 77", 1500);
        if (rAngC.ok && rAngC.sid == 0x62 && rAngC.payload.length >= 4) {
            byte raw = rAngC.payload[3];
            ui.log(String.format(Locale.US, "TGT_ANG_COL (DC77) = %.1f deg (raw %d / 0x%02X)", raw / 10.0, raw, raw & 0xFF));
        } else {
            ui.log("TGT_ANG_COL (DC77): " + formatErr(rAngC));
        }
    }

    public List<String> readModuleDtcs(String tx, String rx, String maskHex) throws IOException {
        List<String> out = new ArrayList<>();
        UdsResponse r = obd.sendUds(tx, rx, "19 02 " + maskHex, 2500);
        if (!r.ok) {
            ui.log("  " + tx + " 19 02 " + maskHex + " -> " + formatErr(r));
            return out;
        }
        if (r.sid != 0x59 || r.payload.length < 3) {
            ui.log("  " + tx + " unexpected 19 02 reply: " + r.payloadHex());
            return out;
        }
        int availMask = r.payload[2] & 0xFF;
        int count = (r.payload.length - 3) / 4;
        ui.log(String.format(Locale.US, "  %s: availMask=0x%02X, DTC count=%d", tx, availMask, count));
        for (int i = 0; i < count; i++) {
            int off = 3 + i * 4;
            int b0 = r.payload[off] & 0xFF;
            int b1 = r.payload[off + 1] & 0xFF;
            int ftb = r.payload[off + 2] & 0xFF;
            int st = r.payload[off + 3] & 0xFF;
            String code = UdsResponse.formatDtc(b0, b1, ftb);
            String desc = String.format(Locale.US, "%s [st=0x%02X: %s]", code, st, UdsResponse.decodeStatusByte(st));
            ui.log("    DTC: " + desc);
            out.add(code + "(0x" + String.format(Locale.US, "%02X", st) + ")");
        }
        return out;
    }

    /**
     * Clear DTCs on SBS/MRCC (0x764) using exact IDS command 14 FF FF FF,
     * then wait 1.5s and immediately re-read DTCs to show whether C1A67-78 stayed cleared.
     */
    public void clearMrccDtcs() throws IOException {
        resetCancel();
        ui.log("========== CLEAR SBS/MRCC DTCs (14 FF FF FF) ==========");
        UdsResponse r = obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 3000);
        if (r.ok && r.sid == 0x54) {
            ui.log("SBS/MRCC Clear DTC -> POSITIVE RESPONSE (54)");
        } else {
            ui.log("SBS/MRCC Clear DTC -> FAILED: " + formatErr(r));
        }
        ui.log("Waiting 1500 ms before re-reading SBS/MRCC DTCs...");
        sleepQuiet(1500);
        List<String> after = readModuleDtcs(MRCC_TX, MRCC_RX, "FF");
        String status = after.isEmpty() ? "Cleared! 0 DTCs present." : "Still present: " + String.join(", ", after);
        ui.log("After clear: " + status);
        ui.setSummary("Clear SBS/MRCC: " + status);
    }

    /**
     * Clear DTCs across all standard Mazda HS-CAN modules (so no stale ABS/DSC/FSC/PCM code blocks MRCC).
     */
    public void clearAllModulesDtcs() throws IOException {
        resetCancel();
        ui.log("========== CLEAR ALL HS-CAN MODULES DTCs ==========");
        StringBuilder sb = new StringBuilder("Clear All Results:\n");
        for (ModuleDef m : HSCAN_MODULES) {
            if (cancelled) { ui.log("Cancelled."); break; }
            UdsResponse r = obd.sendUds(m.tx, m.rx, "14 FF FF FF", 6000);
            String res = (r.ok && r.sid == 0x54) ? "OK (54)" : formatErr(r);
            ui.log("  Clear " + m.name + " (" + m.tx + "): " + res);
            sb.append("  ").append(m.name).append(": ").append(res).append("\n");
        }
        ui.log("Waiting 1500 ms, then re-reading SBS/MRCC DTCs...");
        sleepQuiet(1500);
        List<String> after = readModuleDtcs(MRCC_TX, MRCC_RX, "FF");
        sb.append("SBS/MRCC after clear: ").append(after.isEmpty() ? "NONE" : String.join(", ", after));
        ui.setSummary(sb.toString());
    }

    /**
     * Execute exact Mazda IDS routine sequence on SBS/MRCC (0x764/0x76C):
     *   - System Initialize: routineId = "3021" (FT_MRCC_INIT_01.umf)
     *   - Radar Aiming:      routineId = "202F" (FT_MRCC_AIM_01.umf)
     *
     * Exact IDS sequence:
     *   1. Optional 15-second pre-wait (DP.TimingBargraph(15s) / FORScan DELAY_BEFORE=15000ms)
     *   2. Connect 0x764/0x76C
     *   3. Enter Extended Diagnostic Session (10 03)
     *   4. Start periodic TesterPresent (3E 80 every 2000ms)
     *   5. Start Routine: 31 01 <RID>
     *   6. Poll Routine Results: 31 03 <RID> every 4s (up to 15 tries on NRC 0x21/0x78)
     *   7. Evaluate result bytes exactly per IDS UMF:
     *      - 3021: b0 == 0x20 -> PASS
     *      - 202F: b0 == 0x20 && b1 == 0x00 -> PASS; else report error code b1
     *   8. Stop TesterPresent
     */
    public void runIdsRoutine(String name, String routineIdHex, boolean skip15sWait) throws IOException {
        resetCancel();
        String ridHi = routineIdHex.substring(0, 2).toUpperCase(Locale.US);
        String ridLo = routineIdHex.substring(2, 4).toUpperCase(Locale.US);
        boolean isAiming = "202F".equalsIgnoreCase(routineIdHex);

        ui.log("========== " + name + " (Routine 0x" + routineIdHex + ") ==========");
        if (!skip15sWait) {
            ui.log("IDS 15-second stabilization wait (matching DP.TimingBargraph)...");
            for (int sec = 15; sec > 0; sec--) {
                if (cancelled) { ui.log("Cancelled during wait."); return; }
                ui.setSummary(name + ": waiting " + sec + "s before session 0x03...");
                sleepQuiet(1000);
            }
        } else {
            ui.log("Skipping 15s wait (checkbox enabled).");
        }

        obd.selectModule(MRCC_TX, MRCC_RX);

        // Critical discovery on GHP9-67Y1X-G: ECU only accepts 31 01 within a short window
        // immediately after 14 FF FF FF! Send Clear DTC right before 10 03 -> 31 01 (0ms gap).
        ui.log("Step 0: Immediate Clear DTC (14 FF FF FF) to open ECU routine window...");
        UdsResponse rClr = obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
        ui.log("Clear reply: " + (rClr.ok ? rClr.payloadHex() : formatErr(rClr)));

        // Step 1: Enter Extended Diagnostic Session 0x03
        ui.log("Step 1: Enter Extended Diagnostic Session (10 03)...");
        UdsResponse rSess = obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2500);
        if (!rSess.ok || rSess.sid != 0x50) {
            String msg = "10 03 FAILED: " + formatErr(rSess);
            ui.log(msg);
            ui.setSummary(name + " FAILED\n" + msg);
            return;
        }
        ui.log("Session 0x03 granted: " + rSess.payloadHex());

        // Step 2: Start periodic TesterPresent (3E 80 every 2000 ms)
        ScheduledExecutorService tpExec = Executors.newSingleThreadScheduledExecutor();
        ScheduledFuture<?> tpTask = tpExec.scheduleAtFixedRate(() -> {
            if (!cancelled && obd.isConnected()) {
                try {
                    obd.sendTesterPresentQuiet(MRCC_TX, MRCC_RX);
                } catch (IOException e) {
                    ui.log("TesterPresent err: " + e.getMessage());
                }
            }
        }, 1500, 2000, TimeUnit.MILLISECONDS);

        try {
            // Step 3: Start Routine (31 01 <RID>)
            ui.log("Step 2: Start Routine (31 01 " + ridHi + " " + ridLo + ")...");
            UdsResponse rStart = obd.sendUds(MRCC_TX, MRCC_RX, "31 01 " + ridHi + " " + ridLo, 4000);
            if (!rStart.ok || rStart.sid != 0x71) {
                String msg = "Start Routine 31 01 " + routineIdHex + " REJECTED: " + formatErr(rStart);
                ui.log(msg);
                if (rStart.isNegative && rStart.nrc == 0x22) {
                    ui.log(">>> ECU returned NRC 0x22 (conditionsNotCorrect) on START routine!");
                    ui.log(">>> Check: IG-ON Engine OFF (RPM=0), P/N gear, VPWR >= 11.8V, no blocking ABS/DSC/FSC/PCM DTCs.");
                }
                ui.setSummary(name + " REJECTED\n" + msg);
                return;
            }
            ui.log("Start Routine ACCEPTED: " + rStart.payloadHex());

            // Step 4: Poll Routine Results (31 03 <RID>) up to 15 retries every 4s (exact IDS logic)
            for (int attempt = 1; attempt <= 15; attempt++) {
                if (cancelled) {
                    ui.log("Cancelled by user.");
                    ui.setSummary(name + ": Cancelled");
                    return;
                }
                ui.setSummary(name + ": polling 31 03 " + routineIdHex + " (attempt " + attempt + "/15)...");
                ui.log("Step 3: Request Routine Results (31 03 " + ridHi + " " + ridLo + "), attempt " + attempt + "/15...");
                UdsResponse rRes = obd.sendUds(MRCC_TX, MRCC_RX, "31 03 " + ridHi + " " + ridLo, 4000);

                if (rRes.isNegative && (rRes.nrc == 0x21 || rRes.nrc == 0x78)) {
                    ui.log("ECU busy (" + formatErr(rRes) + "), waiting 4000 ms...");
                    sleepQuiet(4000);
                    continue;
                }
                if (!rRes.ok || rRes.sid != 0x71) {
                    String msg = "Result 31 03 " + routineIdHex + " FAILED: " + formatErr(rRes);
                    ui.log(msg);
                    ui.setSummary(name + " FAILED\n" + msg);
                    return;
                }

                // Positive response: 71 03 <ridHi> <ridLo> <b0> <b1> ...
                ui.log("Result 31 03 " + routineIdHex + " POSITIVE: " + rRes.payloadHex());
                int b0 = (rRes.payload.length > 4) ? (rRes.payload[4] & 0xFF) : -1;
                int b1 = (rRes.payload.length > 5) ? (rRes.payload[5] & 0xFF) : -1;
                ui.log(String.format(Locale.US, "Parsed routine result bytes: b0=0x%02X (%d), b1=0x%02X (%d)", b0, b0, b1, b1));

                // Check in-progress indicator (0x10 / 0x01 or busy) vs IDS pass/fail:
                // IDS FT_MRCC_AIM_01: b0==0x20 && b1==0x00 -> PASS; b0==0x20 && b1!=0 -> FAIL(code=b1); b0==0x21 -> FAIL(code=b1)
                // IDS FT_MRCC_INIT_01: b0==0x20 -> PASS
                if (isAiming) {
                    if (b0 == 0x20 && b1 == 0x00) {
                        ui.log(">>> RADAR AIMING PASSED! Turn Ignition OFF now.");
                        ui.setSummary("Radar Aiming (202F): PASSED!\nResult: " + rRes.payloadHex() + "\nTurn Ignition OFF.");
                        return;
                    } else if (b0 == 0x20 || b0 == 0x21) {
                        String reason = decodeAimErr(b1);
                        String msg = String.format(Locale.US, "Aiming UNSUCCESSFUL: b0=0x%02X, code b1=%d (%s)", b0, b1, reason);
                        ui.log(">>> " + msg);
                        ui.setSummary("Radar Aiming (202F): FAILED\n" + msg);
                        return;
                    } else {
                        ui.log("Aiming status b0=0x" + String.format(Locale.US, "%02X", b0) + " (still running or unknown), waiting 4000 ms...");
                        sleepQuiet(4000);
                    }
                } else {
                    if (b0 == 0x20 && (b1 <= 0)) {
                        ui.log(">>> SYSTEM INITIALIZE PASSED! Turn Ignition OFF now.");
                        ui.setSummary("System Initialize (3021): PASSED!\nResult: " + rRes.payloadHex() + "\nTurn Ignition OFF.");
                        return;
                    } else if (b0 == 0x20 || b0 == 0x21) {
                        String reason = decodeAimErr(b1);
                        String msg = String.format(Locale.US, "System Initialize UNSUCCESSFUL: b0=0x%02X, code b1=%d (%s)", b0, b1, reason);
                        ui.log(">>> " + msg);
                        ui.setSummary("System Initialize (3021): FAILED\n" + msg);
                        return;
                    } else {
                        ui.log("Init status b0=0x" + String.format(Locale.US, "%02X", b0) + " (waiting 4000 ms)...");
                        sleepQuiet(4000);
                    }
                }
            }
            ui.log("Timed out after 15 poll attempts.");
            ui.setSummary(name + ": TIMED OUT after 15 attempts");
        } finally {
            tpTask.cancel(false);
            tpExec.shutdownNow();
            ui.log("Stopped TesterPresent.");
            // Return to default session cleanly
            try {
                obd.sendUds(MRCC_TX, MRCC_RX, "10 01", 1000);
            } catch (IOException ignored) {}
        }
    }

    /**
     * FULL AUTO LOOP:
     * 1. Reads Voltage, KOEO (PCM RPM/Speed), and Steering/Brake/Parking-Brake/Door/Hood/Yaw/Accel DIDs
     *    from ABS/DSC (760), BCM (726), EPS (730), IC (720), SSU (731), FSC (706).
     * 2. Reads SBS/MRCC (764) VPWR, live target DIDs, DTCs, decoded 19 04 snapshot, and 19 06 ExtData.
     * 3. Runs automated NRC 0x22 unlock loop for System Initialize (3021) & Radar Aiming (202F):
     *    - A: Immediate 14 FF FF FF -> 10 03 -> 31 01 30 21 (0ms delay) & 20 2F
     *    - B: 10 03 -> 14 FF FF FF -> 31 01 30 21 & 20 2F (clear inside Extended Session)
     *    - C: 10 03 -> 85 02 (DTC off) -> 14 FF FF FF -> 31 01 30 21 & 20 2F -> 85 01
     *    - D: 10 03 -> 3E 80 -> 300ms -> 31 01 30 21 & 20 2F (exact IDS order)
     *    - E: 11 01 Hard Reset (fallback 11 03 Soft Reset) -> wait 1500ms -> 14 FF FF FF -> 10 03 -> 31 01 30 21 & 20 2F
     *    - F: Read-only probes in 10 03: 31 03 3021/202F, 27 01/03/11 seed check, F186 & DC70..DC7F DIDs
     *    If ANY 31 01 succeeds (71 01), immediately starts TesterPresent and polls 31 03 to completion!
     */
    public void runFullAutoLoop() throws IOException {
        resetCancel();
        StringBuilder sum = new StringBuilder();
        ui.log("======================================================");
        ui.log("========== FULL AUTO LOOP (CHASSIS + NRC 22) =========");
        ui.log("======================================================");
        ui.setSummary("Auto Loop: Phase 1 - Reading voltage & chassis DIDs...");

        // --- PHASE 1: Voltage, PCM KOEO, and Chassis DIDs ---
        String vbat = obd.sendRaw("ATRV", 1500);
        sum.append("VBAT=").append(vbat);

        UdsResponse rRpm = obd.sendUds("7E0", "7E8", "01 0C", 1500);
        if (rRpm.ok && rRpm.sid == 0x41 && rRpm.payload.length >= 4) {
            double rpm = (((rRpm.payload[2] & 0xFF) << 8) | (rRpm.payload[3] & 0xFF)) / 4.0;
            ui.log(String.format(Locale.US, "PCM RPM = %.0f", rpm));
            sum.append(String.format(Locale.US, " RPM=%.0f", rpm));
        }
        UdsResponse rSpd = obd.sendUds("7E0", "7E8", "01 0D", 1500);
        if (rSpd.ok && rSpd.sid == 0x41 && rSpd.payload.length >= 3) {
            int kph = rSpd.payload[2] & 0xFF;
            ui.log("PCM Speed = " + kph + " km/h");
            sum.append(" VSS=").append(kph).append("\n");
        } else {
            sum.append("\n");
        }

        // ABS/DSC (760/768): Steering, Brake, Parking Brake, Yaw, Accel
        ui.log("--- ABS/DSC (760/768) Steering / Brake / ParkBrake / IMU ---");
        if (!cancelled) {
            UdsResponse abs2b00 = readDidLogged("ABS", "760", "768", "2B00", "BRAKE/P_BRAKE/R_GEAR");
            if (abs2b00.ok && abs2b00.sid == 0x62 && abs2b00.payload.length >= 7) {
                long w = readBeU32(abs2b00.payload, 3);
                int brk = (int) ((w >> 31) & 1);
                int pbrk = (int) ((w >> 29) & 1);
                int rgear = (int) ((w >> 23) & 1);
                String s = String.format(Locale.US, "ABS 2B00=0x%08X -> BRAKE_SW=%d P_BRAKE_SW=%d R_GEAR=%d", w, brk, pbrk, rgear);
                ui.log("  DECODED: " + s);
                sum.append("ABS: BRK=").append(brk).append(" PBRK=").append(pbrk).append(" REV=").append(rgear);
            }
            UdsResponse absStrC = readDidLogged("ABS", "760", "768", "3302", "STR_ANG_C");
            if (absStrC.ok && absStrC.sid == 0x62 && absStrC.payload.length >= 5) {
                int raw = readBeU16(absStrC.payload, 3);
                short sraw = (short) raw;
                ui.log(String.format(Locale.US, "  ABS STR_ANG_C raw=0x%04X (signed=%d, *0.1=%.1f deg)", raw, sraw, sraw * 0.1));
                sum.append(String.format(Locale.US, " STR=%.1f(raw:%d)\n", sraw * 0.1, sraw));
            } else {
                sum.append("\n");
            }
            readDidLogged("ABS", "760", "768", "3002", "STR_ANG_R");
            readDidLogged("ABS", "760", "768", "2033", "YAW_RATE_C");
            readDidLogged("ABS", "760", "768", "2B0B", "YAW_RATE_R");
            readDidLogged("ABS", "760", "768", "3B63", "LAT_ACCL_C");
            readDidLogged("ABS", "760", "768", "2B0C", "LAT_ACCL_R");
            readDidLogged("ABS", "760", "768", "4175", "LON_ACCL_C");
            readDidLogged("ABS", "760", "768", "2B11", "LON_ACCL_R");
        }

        // BCM (726/72E): Doors, Hood, Trunk, Brake, Shift/IG
        ui.log("--- BCM (726/72E) Doors / Hood / Trunk / Brake ---");
        if (!cancelled) {
            UdsResponse bcmDa73 = readDidLogged("BCM", "726", "72E", "DA73", "DOORS/HOOD/TRUNK");
            if (bcmDa73.ok && bcmDa73.sid == 0x62 && bcmDa73.payload.length >= 6) {
                long w = readBeN(bcmDa73.payload, 3, Math.min(4, bcmDa73.payload.length - 3));
                int nBytes = bcmDa73.payload.length - 3;
                int shiftAdj = (nBytes == 3) ? 0 : 0;
                int dD = (int) ((w >> (23 + shiftAdj)) & 1);
                int dP = (int) ((w >> (22 + shiftAdj)) & 1);
                int dLR = (int) ((w >> (21 + shiftAdj)) & 1);
                int dRR = (int) ((w >> (20 + shiftAdj)) & 1);
                int dAll = (int) ((w >> (19 + shiftAdj)) & 1);
                int trunk = (int) ((w >> (18 + shiftAdj)) & 1);
                int hood = (int) ((w >> (17 + shiftAdj)) & 1);
                String s = String.format(Locale.US,
                        "BCM DA73(%dB)=0x%X -> D=%d P=%d LR=%d RR=%d ALL=%d TRUNK=%d HOOD=%d",
                        nBytes, w, dD, dP, dLR, dRR, dAll, trunk, hood);
                ui.log("  DECODED: " + s);
                sum.append(String.format(Locale.US, "BCM: Doors=%d%d%d%d(All=%d) Hood=%d Trk=%d\n",
                        dD, dP, dLR, dRR, dAll, hood, trunk));
            }
            readDidLogged("BCM", "726", "72E", "DB21", "BRAKE_SW/STOP_LMP");
            readDidLogged("BCM", "726", "72E", "DA05", "IG1/BRK_FLUID/SHIFT");
            readDidLogged("BCM", "726", "72E", "2B00", "TYPE1_BRK/PBRK");
            readDidLogged("BCM", "726", "72E", "C150", "TYPE1_DOORS");
            readDidLogged("BCM", "726", "72E", "C154", "TYPE1_HOOD");
        }

        // EPS (730/738), IC (720/728), SSU (731/739), FSC (706/70E)
        ui.log("--- EPS / IC / SSU / FSC Conditions ---");
        if (!cancelled) {
            readDidLogged("EPS", "730", "738", "3302", "STR_ANG");
            readDidLogged("EPS", "730", "738", "D900", "STR_AB_EST");
            UdsResponse icDb61 = readDidLogged("IC", "720", "728", "DB61", "P_BRAKE_SW/AT_SW");
            if (icDb61.ok && icDb61.sid == 0x62 && icDb61.payload.length >= 7) {
                long w = readBeU32(icDb61.payload, 3);
                ui.log(String.format(Locale.US, "  IC DB61=0x%08X -> P_BRAKE_SW(bit7)=%d", w, (w >> 7) & 1));
            }
            readDidLogged("IC",  "720", "728", "DB62", "R_GEAR_SW");
            readDidLogged("SSU", "731", "739", "D97B", "IG_POS/IG1/IG2/SFT_LK");
            readDidLogged("SSU", "731", "739", "D973", "BRAKE_SW1");
            readDidLogged("SSU", "731", "739", "D111", "VPWR_B2");
            readDidLogged("FSC", "706", "70E", "2032", "CAM_AIM_PITCH/ROLL/YAW");
            readDidLogged("FSC", "706", "70E", "2B00", "BRAKE_SW");
        }

        // --- PHASE 2: SBS/MRCC Baseline + Decoded Snapshot ---
        ui.log("--- PHASE 2: SBS/MRCC (764/76C) Baseline & Snapshot ---");
        ui.setSummary("Auto Loop: Phase 2 - Reading SBS/MRCC baseline...");
        obd.selectModule(MRCC_TX, MRCC_RX);
        UdsResponse rVpwr = obd.sendUds(MRCC_TX, MRCC_RX, "22 D1 11", 1500);
        if (rVpwr.ok && rVpwr.sid == 0x62 && rVpwr.payload.length >= 4) {
            double v = (rVpwr.payload[3] & 0xFF) / 10.0;
            ui.log(String.format(Locale.US, "SBS/MRCC VPWR (D111) = %.1f V (raw 0x%02X)", v, rVpwr.payload[3] & 0xFF));
            sum.append(String.format(Locale.US, "MRCC VPWR=%.1fV", v));
        }
        readRadarLiveDids();
        readModuleDtcs(MRCC_TX, MRCC_RX, "FF");
        UdsResponse snap = obd.sendUds(MRCC_TX, MRCC_RX, "19 04 5A 67 78 FF", 2500);
        if (snap.ok) {
            ui.log("Snapshot 19 04: " + snap.payloadHex());
            decodeSnapshotLog(snap.payload);
        } else {
            ui.log("Snapshot 19 04: " + formatErr(snap));
        }
        UdsResponse ext = obd.sendUds(MRCC_TX, MRCC_RX, "19 06 5A 67 78 FF", 2500);
        ui.log("ExtData  19 06: " + (ext.ok ? ext.payloadHex() : formatErr(ext)));

        // --- PHASE 3: Automated Unlock Loop for 3021 & 202F ---
        ui.log("======================================================");
        ui.log("--- PHASE 3: AUTO PROBE LOOP (3021 & 202F) ---");
        ui.log("======================================================");
        StringBuilder probeResults = new StringBuilder();
        boolean unlocked = false;

        // Strategy A: Run BOTH Immediate 14 FF FF FF -> 10 03 -> 31 01 30 21 AND 20 2F!
        if (!cancelled) {
            ui.setSummary("Auto Loop [A1]: Immediate Clear -> 10 03 -> Sys Init (3021)...");
            ui.log("[Probe A1] Immediate: 14 FF FF FF -> 10 03 -> 31 01 30 21 (0ms gap)");
            obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
            obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
            boolean ok3021 = tryRoutineAndPoll("Probe A1 (Init 3021)", "3021", probeResults);
            safeDefaultSession();

            if (!cancelled) {
                ui.setSummary("Auto Loop [A2]: Immediate Clear -> 10 03 -> Radar Aim (202F)...");
                ui.log("[Probe A2] Immediate: 14 FF FF FF -> 10 03 -> 31 01 20 2F (0ms gap)");
                obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
                obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
                boolean ok202f = tryRoutineAndPoll("Probe A2 (Aim 202F)", "202F", probeResults);
                safeDefaultSession();
                unlocked = ok3021 && ok202f;
            }
        }

        // Strategy B: 10 03 -> 14 FF FF FF -> 31 01 (clear INSIDE Extended Session, 0ms gap)
        if (!cancelled && !unlocked) {
            ui.setSummary("Auto Loop [B/F]: 10 03 -> Clear -> 31 01...");
            ui.log("[Probe B1] Extended Session Clear: 10 03 -> 14 FF FF FF -> 31 01 30 21");
            obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
            obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
            unlocked = tryRoutineAndPoll("Probe B1 (Init 3021)", "3021", probeResults);
            if (!unlocked && !cancelled) {
                ui.log("[Probe B2] Extended Session Clear: 14 FF FF FF -> 31 01 20 2F");
                obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
                unlocked = tryRoutineAndPoll("Probe B2 (Aim 202F)", "202F", probeResults);
            }
            safeDefaultSession();
        }

        // Strategy C: 10 03 -> 85 02 (ControlDTCSetting OFF) -> 14 FF FF FF -> 31 01 -> 85 01
        if (!cancelled && !unlocked) {
            ui.setSummary("Auto Loop [C/F]: 10 03 -> 85 02 -> Clear -> 31 01...");
            ui.log("[Probe C] DTC-Off Clear: 10 03 -> 85 02 -> 14 FF FF FF -> 31 01 30 21 & 20 2F");
            obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
            UdsResponse r85 = obd.sendUds(MRCC_TX, MRCC_RX, "85 02", 2000);
            ui.log("  85 02 reply: " + (r85.ok ? r85.payloadHex() : formatErr(r85)));
            obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
            UdsResponse rChk = obd.sendUds(MRCC_TX, MRCC_RX, "19 02 FF", 2000);
            ui.log("  Immediate 19 02 FF with 85 02: " + (rChk.ok ? rChk.payloadHex() : formatErr(rChk)));
            unlocked = tryRoutineAndPoll("Probe C1 (Init 3021)", "3021", probeResults);
            if (!unlocked && !cancelled) {
                unlocked = tryRoutineAndPoll("Probe C2 (Aim 202F)", "202F", probeResults);
            }
            obd.sendUds(MRCC_TX, MRCC_RX, "85 01", 1500);
            safeDefaultSession();
        }

        // Strategy D: Exact IDS order: 10 03 -> 3E 80 -> 300ms -> 31 01
        if (!cancelled && !unlocked) {
            ui.setSummary("Auto Loop [D/F]: 10 03 -> 3E 80 -> 31 01...");
            ui.log("[Probe D] Exact IDS order: 10 03 -> 3E 80 -> 300ms -> 31 01 30 21 & 20 2F");
            obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
            obd.sendTesterPresentQuiet(MRCC_TX, MRCC_RX);
            sleepQuiet(300);
            unlocked = tryRoutineAndPoll("Probe D1 (Init 3021)", "3021", probeResults);
            if (!unlocked && !cancelled) {
                unlocked = tryRoutineAndPoll("Probe D2 (Aim 202F)", "202F", probeResults);
            }
            safeDefaultSession();
        }

        // Strategy E: ECU Reset (11 01 Hard, fallback 11 03 Soft) -> wait 1500ms -> Clear -> 10 03 -> 31 01
        if (!cancelled && !unlocked) {
            ui.setSummary("Auto Loop [E/F]: ECU Reset 11 01 -> Clear -> 31 01...");
            ui.log("[Probe E] ECU Reset (11 01 / 11 03) -> wait 1500ms -> Clear -> 10 03 -> 31 01");
            UdsResponse rRst = obd.sendUds(MRCC_TX, MRCC_RX, "11 01", 2500);
            ui.log("  11 01 HardReset reply: " + (rRst.ok ? rRst.payloadHex() : formatErr(rRst)));
            if (!rRst.ok) {
                rRst = obd.sendUds(MRCC_TX, MRCC_RX, "11 03", 2500);
                ui.log("  11 03 SoftReset reply: " + (rRst.ok ? rRst.payloadHex() : formatErr(rRst)));
            }
            if (rRst.ok) {
                ui.log("  Waiting 1500ms after ECU reset...");
                sleepQuiet(1500);
                obd.sendUds(MRCC_TX, MRCC_RX, "14 FF FF FF", 4000);
                obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
                unlocked = tryRoutineAndPoll("Probe E1 (Init 3021)", "3021", probeResults);
                if (!unlocked && !cancelled) {
                    unlocked = tryRoutineAndPoll("Probe E2 (Aim 202F)", "202F", probeResults);
                }
                safeDefaultSession();
            } else {
                probeResults.append("E(Reset):").append(shortErr(rRst)).append(" ");
            }
        }

        // Strategy F: Read-only service & DID discovery inside 10 03
        if (!cancelled) {
            ui.setSummary("Auto Loop [F/F]: Probing 10 03 DIDs, 31 03, & 27 seed...");
            ui.log("[Probe F] Extended Session (10 03) read-only discovery:");
            obd.sendUds(MRCC_TX, MRCC_RX, "10 03", 2000);
            String[] roCmds = new String[] {
                "22 F1 86", "22 DC E0", "22 DD 06", "22 DD 02",
                "22 DC 70", "22 DC 71", "22 DC 72", "22 DC 73",
                "22 DC 78", "22 DC 79", "22 DC 7A", "22 DC 7B",
                "22 D1 00", "22 D1 10", "22 D1 12",
                "31 03 30 21", "31 03 20 2F",
                "27 01", "27 03", "27 11"
            };
            for (String cmd : roCmds) {
                if (cancelled) break;
                UdsResponse r = obd.sendUds(MRCC_TX, MRCC_RX, cmd, 1500);
                ui.log("  " + cmd + " -> " + (r.ok ? "OK: " + r.payloadHex() : shortErr(r)));
            }
            safeDefaultSession();
        }

        // Final DTC check
        ui.log("--- Final SBS/MRCC DTC check ---");
        List<String> finalDtcs = readModuleDtcs(MRCC_TX, MRCC_RX, "FF");
        sum.append(" | Final DTCs: ").append(finalDtcs.isEmpty() ? "NONE" : String.join(",", finalDtcs)).append("\n");
        sum.append("Probes: ").append(probeResults.toString().trim());
        ui.log("======================================================");
        ui.log("========== FULL AUTO LOOP COMPLETE ===================");
        ui.log("======================================================");
        ui.setSummary(sum.toString().trim());
    }

    /**
     * Send 31 01 <rid> right now (assumes 10 03 is already active).
     * If accepted (71 01), immediately start 3E 80 keep-alive and poll 31 03 to completion!
     * Returns true if 31 01 was accepted.
     */
    private boolean tryRoutineAndPoll(String tag, String ridHex, StringBuilder summaryOut) throws IOException {
        String ridHi = ridHex.substring(0, 2);
        String ridLo = ridHex.substring(2, 4);
        boolean isAiming = "202F".equalsIgnoreCase(ridHex);
        UdsResponse rStart = obd.sendUds(MRCC_TX, MRCC_RX, "31 01 " + ridHi + " " + ridLo, 4000);
        if (!rStart.ok || rStart.sid != 0x71) {
            ui.log("  " + tag + " -> REJECTED: " + formatErr(rStart));
            summaryOut.append(ridHex).append(":").append(shortErr(rStart)).append(" ");
            return false;
        }
        ui.log("  >>> " + tag + " ACCEPTED!! " + rStart.payloadHex() + " -> Polling 31 03...");
        summaryOut.append(ridHex).append(":ACCEPTED! ");

        ScheduledExecutorService tpExec = Executors.newSingleThreadScheduledExecutor();
        ScheduledFuture<?> tpTask = tpExec.scheduleAtFixedRate(() -> {
            if (!cancelled && obd.isConnected()) {
                try { obd.sendTesterPresentQuiet(MRCC_TX, MRCC_RX); } catch (IOException ignored) {}
            }
        }, 1200, 2000, TimeUnit.MILLISECONDS);
        try {
            for (int attempt = 1; attempt <= 15; attempt++) {
                if (cancelled) break;
                ui.setSummary(tag + " ACCEPTED! Polling 31 03 (" + attempt + "/15)...");
                UdsResponse rRes = obd.sendUds(MRCC_TX, MRCC_RX, "31 03 " + ridHi + " " + ridLo, 4000);
                if (rRes.isNegative && (rRes.nrc == 0x21 || rRes.nrc == 0x78)) {
                    ui.log("  31 03 busy (" + shortErr(rRes) + "), waiting 4000ms...");
                    sleepQuiet(4000);
                    continue;
                }
                if (!rRes.ok || rRes.sid != 0x71) {
                    ui.log("  31 03 error: " + formatErr(rRes));
                    summaryOut.append("Res:").append(shortErr(rRes)).append(" ");
                    return true;
                }
                int b0 = (rRes.payload.length > 4) ? (rRes.payload[4] & 0xFF) : -1;
                int b1 = (rRes.payload.length > 5) ? (rRes.payload[5] & 0xFF) : -1;
                ui.log(String.format(Locale.US, "  31 03 POSITIVE: %s (b0=0x%02X b1=0x%02X)", rRes.payloadHex(), b0, b1));
                if (isAiming && b0 == 0x20 && b1 == 0x00) {
                    ui.log("  >>> RADAR AIMING PASSED! <<<");
                    summaryOut.append("PASSED! ");
                    return true;
                } else if (!isAiming && b0 == 0x20) {
                    ui.log("  >>> SYSTEM INITIALIZE PASSED! <<<");
                    summaryOut.append("PASSED! ");
                    return true;
                } else if (b0 == 0x20 || b0 == 0x21) {
                    String reason = decodeAimErr(b1);
                    ui.log(String.format(Locale.US, "  >>> Routine finished: b0=0x%02X b1=%d (%s)", b0, b1, reason));
                    summaryOut.append(String.format(Locale.US, "ERR_%d(%s) ", b1, reason));
                    return true;
                }
                sleepQuiet(4000);
            }
        } finally {
            tpTask.cancel(false);
            tpExec.shutdownNow();
        }
        return true;
    }

    /**
     * Live radar target monitor (polls DC74 Distance, DC75 RelVel, DC76 Raw Angle, DC77 Corrected Angle)
     * until user taps Cancel Op — useful for placing a reflector target at 0.0 deg for 202F Radar Aiming.
     */
    public void runLiveRadarMonitor() throws IOException {
        resetCancel();
        ui.log("========== LIVE RADAR TARGET MONITOR (Tap Cancel Op to stop) ==========");
        obd.selectModule(MRCC_TX, MRCC_RX);
        int iter = 0;
        while (!cancelled && obd.isConnected()) {
            iter++;
            UdsResponse rDist = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 74", 1200);
            UdsResponse rAngR = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 76", 1200);
            UdsResponse rAngC = obd.sendUds(MRCC_TX, MRCC_RX, "22 DC 77", 1200);
            UdsResponse rVpwr = obd.sendUds(MRCC_TX, MRCC_RX, "22 D1 11", 1200);

            String distStr = "N/A";
            if (rDist.ok && rDist.sid == 0x62 && rDist.payload.length >= 5) {
                int raw = readBeU16(rDist.payload, 3);
                distStr = (raw == 0x0CCC) ? "NO TARGET (327.6m)" : String.format(Locale.US, "%.1f m", raw / 10.0);
            }
            String angRStr = (rAngR.ok && rAngR.sid == 0x62 && rAngR.payload.length >= 4)
                    ? String.format(Locale.US, "%+.1f deg", rAngR.payload[3] / 10.0) : "N/A";
            String angCStr = (rAngC.ok && rAngC.sid == 0x62 && rAngC.payload.length >= 4)
                    ? String.format(Locale.US, "%+.1f deg", rAngC.payload[3] / 10.0) : "N/A";
            String vStr = (rVpwr.ok && rVpwr.sid == 0x62 && rVpwr.payload.length >= 4)
                    ? String.format(Locale.US, "%.1f V", (rVpwr.payload[3] & 0xFF) / 10.0) : "N/A";

            ui.setSummary(String.format(Locale.US,
                    "LIVE RADAR (#%d) [Tap Cancel Op to stop]\nDistance : %s\nRaw Angle: %s | Corr Angle: %s\nMRCC VPWR: %s",
                    iter, distStr, angRStr, angCStr, vStr));
            sleepQuiet(400);
        }
        ui.log("========== LIVE RADAR MONITOR STOPPED ==========");
    }

    public static String decodeAimErr(int code) {
        switch (code) {
            case 0: return "OK";
            case 1: return "Vehicle Condition Error";
            case 2: return "Target Width Out of Range";
            case 3: return "Target Does Not Exist";
            case 4: return "Target Is Moving";
            case 5: return "Several Targets Exist";
            case 6: return "Target Angle Out of Range";
            case 7: return "Target Distance Out of Range";
            default: return "Code 0x" + String.format(Locale.US, "%02X", code & 0xFF);
        }
    }

    private void safeDefaultSession() {
        try { obd.sendUds(MRCC_TX, MRCC_RX, "10 01", 1000); } catch (IOException ignored) {}
    }

    private UdsResponse readDidLogged(String mod, String tx, String rx, String didHex, String label) throws IOException {
        UdsResponse r = obd.sendUds(tx, rx, "22 " + didHex.substring(0, 2) + " " + didHex.substring(2), 1500);
        if (r.ok && r.sid == 0x62) {
            ui.log("  " + mod + " " + didHex + " (" + label + ") = " + r.payloadHex());
        } else {
            ui.log("  " + mod + " " + didHex + " (" + label + ") -> " + shortErr(r));
        }
        return r;
    }

    private void decodeSnapshotLog(byte[] p) {
        // Parse 59 04 <DTC 3B> <st 1B> <recNum 1B> <numDids 1B> [didHi didLo data...]
        if (p == null || p.length < 10) return;
        for (int i = 8; i + 2 < p.length; i++) {
            int did = ((p[i] & 0xFF) << 8) | (p[i + 1] & 0xFF);
            if (did == 0xDCE0 && i + 3 < p.length) {
                int w = ((p[i + 2] & 0xFF) << 8) | (p[i + 3] & 0xFF);
                String[] vss = {"STOP", "0-10km/h", ">10km/h", "FAIL"};
                String[] rpm = {"EngStop", "<1500", ">1500", "FAIL"};
                String[] app = {"Off", "<20%", ">20%", "FAIL"};
                String[] shf = {"P/N", "D", "R", "FAIL"};
                String[] ect = {"<0C", "0-80C", ">80C", "FAIL"};
                ui.log(String.format(Locale.US,
                        "  SNAP DCE0=0x%04X -> VSS=%s RPM=%s APP=%s SHIFT=%s ECT=%s CFG=%d",
                        w, vss[w & 3], rpm[(w >> 2) & 3], app[(w >> 4) & 3],
                        shf[(w >> 6) & 3], ect[(w >> 8) & 3], (w >> 14) & 3));
            } else if (did == 0xDD06 && i + 2 < p.length) {
                int m = p[i + 2] & 0x1F;
                ui.log(String.format(Locale.US, "  SNAP DD06 PWR_MODE=0x%02X (6=IG-ON, 7=Running)", m));
            } else if (did == 0xDD02 && i + 2 < p.length) {
                ui.log(String.format(Locale.US, "  SNAP DD02 IC_VPWR=%.2f V", (p[i + 2] & 0xFF) / 4.0));
            } else if (did == 0xD111 && i + 2 < p.length) {
                ui.log(String.format(Locale.US, "  SNAP D111 VPWR=%.1f V", (p[i + 2] & 0xFF) / 10.0));
            }
        }
    }

    private static int readBeU16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static long readBeU32(byte[] b, int off) {
        return (((long) (b[off] & 0xFF)) << 24)
                | (((long) (b[off + 1] & 0xFF)) << 16)
                | (((long) (b[off + 2] & 0xFF)) << 8)
                | ((long) (b[off + 3] & 0xFF));
    }

    private static long readBeN(byte[] b, int off, int len) {
        long v = 0;
        for (int i = 0; i < len; i++) {
            v = (v << 8) | (b[off + i] & 0xFF);
        }
        return v;
    }

    private static String shortErr(UdsResponse r) {
        if (r.isNegative) return String.format(Locale.US, "NRC_%02X(%s)", r.nrc, UdsResponse.nrcName(r.nrc));
        if (r.error != null) return r.error;
        return r.payloadHex();
    }

    private static String formatErr(UdsResponse r) {
        if (r.error != null) return r.error + " [raw: " + r.raw.replace("\n", " | ") + "]";
        return r.payloadHex();
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
