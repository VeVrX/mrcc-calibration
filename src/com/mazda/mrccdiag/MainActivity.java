package com.mazda.mrccdiag;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_BT_PERMS = 1001;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat tsFmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private final StringBuilder rawLogBuffer = new StringBuilder();

    private ObdLinkClient obd;
    private MrccProcedures procs;
    private BluetoothDevice selectedDevice;

    private TextView tvStatus;
    private TextView tvSummary;
    private TextView tvLog;
    private ScrollView logScroll;
    private CheckBox cbSkipWait;
    private EditText etManualCmd;

    private Button btnConnect;
    private Button btnCheck;
    private Button btnClearMrcc;
    private Button btnClearAll;
    private Button btnSysInit;
    private Button btnRadarAim;
    private Button btnAutoLoop;
    private Button btnLiveRadar;
    private Button btnSendRaw;
    private Button btnStop;

    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        obd = new ObdLinkClient(this::appendLog);
        procs = new MrccProcedures(obd, new MrccProcedures.UiCallback() {
            @Override
            public void log(String msg) {
                appendLog(msg);
            }

            @Override
            public void setSummary(String summary) {
                mainHandler.post(() -> tvSummary.setText(summary));
            }
        });

        buildUi();
        appendLog("Mazda MRCC Diag v1.2 ready (Target: SBS/MRCC 0x764/0x76C, HS-CAN 500k).");
        appendLog("Pair OBDLink MX in Android Bluetooth settings, then tap Connect.");
        ensureBtPermissions();
    }

    private void buildUi() {
        int pad = dp(10);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#121417"));
        root.setPadding(pad, dp(28), pad, pad);

        // Header + status
        TextView title = new TextView(this);
        title.setText("Mazda SBS/MRCC Diag (0x764 / 0x76C)");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        tvStatus = new TextView(this);
        tvStatus.setText("Disconnected (OBDLink MX BT SPP)");
        tvStatus.setTextColor(Color.parseColor("#FFB74D"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvStatus.setPadding(0, dp(2), 0, dp(6));
        root.addView(tvStatus);

        // Row 1: Connect / Check Conditions
        LinearLayout row1 = makeRow();
        btnConnect = makeButton("Connect OBDLink", "#1E88E5");
        btnConnect.setOnClickListener(v -> onConnectClicked());
        btnCheck = makeButton("Check Conditions", "#2E7D32");
        btnCheck.setOnClickListener(v -> runTask("Check Conditions", () -> procs.runCheckConditions()));
        row1.addView(btnConnect, weightParams());
        row1.addView(btnCheck, weightParams());
        root.addView(row1);

        // Row 2: Clear SBS/MRCC / Clear All HS-CAN
        LinearLayout row2 = makeRow();
        btnClearMrcc = makeButton("Clear MRCC (764)", "#EF6C00");
        btnClearMrcc.setOnClickListener(v -> runTask("Clear MRCC DTCs", () -> procs.clearMrccDtcs()));
        btnClearAll = makeButton("Clear All HS-CAN", "#D84315");
        btnClearAll.setOnClickListener(v -> runTask("Clear All DTCs", () -> procs.clearAllModulesDtcs()));
        row2.addView(btnClearMrcc, weightParams());
        row2.addView(btnClearAll, weightParams());
        root.addView(row2);

        // Row 3: System Initialize (3021) / Radar Aiming (202F)
        LinearLayout row3 = makeRow();
        btnSysInit = makeButton("Sys Init (3021)", "#6A1B9A");
        btnSysInit.setOnClickListener(v -> runTask("System Initialize",
                () -> procs.runIdsRoutine("System Initialize", "3021", cbSkipWait.isChecked())));
        btnRadarAim = makeButton("Radar Aim (202F)", "#8E24AA");
        btnRadarAim.setOnClickListener(v -> runTask("Radar Aiming",
                () -> procs.runIdsRoutine("Radar Aiming", "202F", cbSkipWait.isChecked())));
        row3.addView(btnSysInit, weightParams());
        row3.addView(btnRadarAim, weightParams());
        root.addView(row3);

        // Row 4: Full Auto Loop + Live Radar Target Monitor
        LinearLayout row4 = makeRow();
        btnAutoLoop = makeButton("AUTO LOOP (3021+202F)", "#00695C");
        btnAutoLoop.setOnClickListener(v -> runTask("Full Auto Loop", () -> procs.runFullAutoLoop()));
        btnLiveRadar = makeButton("Live Target (DC74..77)", "#1565C0");
        btnLiveRadar.setOnClickListener(v -> runTask("Live Radar Target", () -> procs.runLiveRadarMonitor()));
        row4.addView(btnAutoLoop, weightParams());
        row4.addView(btnLiveRadar, weightParams());
        root.addView(row4);

        // Options row: Skip 15s wait + Stop button
        LinearLayout optRow = makeRow();
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        cbSkipWait = new CheckBox(this);
        cbSkipWait.setText("Skip 15s wait (recommended)");
        cbSkipWait.setChecked(true);
        cbSkipWait.setTextColor(Color.parseColor("#CFD8DC"));
        cbSkipWait.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        optRow.addView(cbSkipWait, weightParams());

        btnStop = makeButton("Cancel Op", "#B71C1C");
        btnStop.setOnClickListener(v -> {
            procs.cancel();
            appendLog("!!! Cancel requested by user !!!");
        });
        optRow.addView(btnStop, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        root.addView(optRow);

        // Summary box
        tvSummary = new TextView(this);
        tvSummary.setText("Summary will appear here after Check Conditions or a routine.");
        tvSummary.setTextColor(Color.parseColor("#E0F2F1"));
        tvSummary.setBackgroundColor(Color.parseColor("#1E242B"));
        tvSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvSummary.setTypeface(Typeface.MONOSPACE);
        tvSummary.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sumLp.setMargins(0, dp(4), 0, dp(6));
        root.addView(tvSummary, sumLp);

        // Manual raw command row (AT or UDS hex to 0x764)
        LinearLayout rawRow = makeRow();
        etManualCmd = new EditText(this);
        etManualCmd.setHint("Raw AT or UDS hex (e.g. 22DCE0, 1003, 31013021)");
        etManualCmd.setHintTextColor(Color.parseColor("#78909C"));
        etManualCmd.setTextColor(Color.WHITE);
        etManualCmd.setBackgroundColor(Color.parseColor("#263238"));
        etManualCmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        etManualCmd.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        etManualCmd.setPadding(dp(8), dp(6), dp(8), dp(6));
        rawRow.addView(etManualCmd, weightParams());

        btnSendRaw = makeButton("Send", "#00838F");
        btnSendRaw.setOnClickListener(v -> onSendManualRaw());
        rawRow.addView(btnSendRaw, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        root.addView(rawRow);

        // Log action bar: Copy / Save+Share / Clear Log
        LinearLayout logBar = makeRow();
        Button btnCopy = makeButton("Copy Log", "#37474F");
        btnCopy.setOnClickListener(v -> copyLogToClipboard());
        Button btnShare = makeButton("Save & Share Log", "#37474F");
        btnShare.setOnClickListener(v -> saveAndShareLog());
        Button btnClearLog = makeButton("Clear Log", "#37474F");
        btnClearLog.setOnClickListener(v -> {
            synchronized (rawLogBuffer) { rawLogBuffer.setLength(0); }
            tvLog.setText("");
        });
        logBar.addView(btnCopy, weightParams());
        logBar.addView(btnShare, weightParams());
        logBar.addView(btnClearLog, weightParams());
        root.addView(logBar);

        // Raw log console (fills remaining screen)
        logScroll = new ScrollView(this);
        logScroll.setBackgroundColor(Color.parseColor("#0A0D10"));
        tvLog = new TextView(this);
        tvLog.setTextColor(Color.parseColor("#B9F6CA"));
        tvLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextIsSelectable(true);
        tvLog.setPadding(dp(6), dp(6), dp(6), dp(6));
        logScroll.addView(tvLog);

        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        logLp.setMargins(0, dp(4), 0, 0);
        root.addView(logScroll, logLp);

        setContentView(root);
        updateButtonStates();
    }

    private LinearLayout makeRow() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        ll.setLayoutParams(lp);
        return ll;
    }

    private LinearLayout.LayoutParams weightParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private Button makeButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(colorHex));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        return b;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private boolean ensureBtPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            List<String> needed = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN);
            }
            if (!needed.isEmpty()) {
                requestPermissions(needed.toArray(new String[0]), REQ_BT_PERMS);
                return false;
            }
        }
        return true;
    }

    private void onConnectClicked() {
        if (obd.isConnected()) {
            worker.execute(() -> {
                procs.cancel();
                obd.disconnect();
                appendLog("Disconnected.");
                mainHandler.post(() -> {
                    tvStatus.setText("Disconnected");
                    tvStatus.setTextColor(Color.parseColor("#FFB74D"));
                    btnConnect.setText("Connect OBDLink");
                    updateButtonStates();
                });
            });
            return;
        }

        if (!ensureBtPermissions()) {
            Toast.makeText(this, "Grant Bluetooth permission, then tap Connect again.", Toast.LENGTH_SHORT).show();
            return;
        }

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = (bm != null) ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Please enable Bluetooth first.", Toast.LENGTH_LONG).show();
            return;
        }

        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (SecurityException se) {
            appendLog("Bluetooth permission denied: " + se.getMessage());
            return;
        }

        if (bonded == null || bonded.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth devices. Pair OBDLink MX in Settings first.", Toast.LENGTH_LONG).show();
            return;
        }

        List<BluetoothDevice> devices = new ArrayList<>(bonded);
        // Sort OBDLink / OBD / STN devices to top
        devices.sort((a, b) -> {
            int sa = scoreDeviceName(a.getName());
            int sb = scoreDeviceName(b.getName());
            if (sa != sb) return Integer.compare(sb, sa);
            String na = a.getName() != null ? a.getName() : "";
            String nb = b.getName() != null ? b.getName() : "";
            return na.compareToIgnoreCase(nb);
        });

        String[] labels = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            String name = devices.get(i).getName();
            labels[i] = (name != null ? name : "(Unnamed)") + "\n" + devices.get(i).getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("Select Paired OBDLink MX")
                .setItems(labels, (dialog, which) -> {
                    selectedDevice = devices.get(which);
                    connectSelected();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private int scoreDeviceName(String name) {
        if (name == null) return 0;
        String u = name.toUpperCase(Locale.US);
        if (u.contains("OBDLINK")) return 3;
        if (u.contains("VLINKER") || u.contains("STN")) return 2;
        if (u.contains("OBD") || u.contains("ELM")) return 1;
        return 0;
    }

    private void connectSelected() {
        if (selectedDevice == null) return;
        setBusy(true);
        mainHandler.post(() -> {
            tvStatus.setText("Connecting to " + selectedDevice.getName() + "...");
            tvStatus.setTextColor(Color.parseColor("#81D4FA"));
        });
        worker.execute(() -> {
            try {
                obd.connect(selectedDevice);
                obd.selectModule(MrccProcedures.MRCC_TX, MrccProcedures.MRCC_RX);
                mainHandler.post(() -> {
                    tvStatus.setText("Connected: " + selectedDevice.getName() + " (HS-CAN 500k -> 0x764/0x76C)");
                    tvStatus.setTextColor(Color.parseColor("#69F0AE"));
                    btnConnect.setText("Disconnect");
                });
            } catch (Exception e) {
                appendLog("CONNECTION FAILED: " + e.getMessage());
                obd.disconnect();
                mainHandler.post(() -> {
                    tvStatus.setText("Connection failed: " + e.getMessage());
                    tvStatus.setTextColor(Color.parseColor("#FF5252"));
                    btnConnect.setText("Connect OBDLink");
                });
            } finally {
                setBusy(false);
            }
        });
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void runTask(String label, ThrowingRunnable task) {
        if (!obd.isConnected()) {
            Toast.makeText(this, "Connect to OBDLink MX first.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (busy) {
            Toast.makeText(this, "Another operation is running.", Toast.LENGTH_SHORT).show();
            return;
        }
        setBusy(true);
        worker.execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                appendLog(label + " ERROR: " + e.getMessage());
                mainHandler.post(() -> tvSummary.setText(label + " ERROR: " + e.getMessage()));
            } finally {
                autoSaveLogQuiet(label);
                setBusy(false);
            }
        });
    }

    private void onSendManualRaw() {
        String cmd = etManualCmd.getText().toString().trim();
        if (cmd.isEmpty()) return;
        runTask("Manual Cmd", () -> {
            String clean = cmd.replaceAll("\\s+", "").toUpperCase(Locale.US);
            if (clean.startsWith("AT") || clean.startsWith("ST")) {
                obd.sendRaw(clean, 2500);
            } else {
                UdsResponse r = obd.sendUds(MrccProcedures.MRCC_TX, MrccProcedures.MRCC_RX, clean, 3500);
                appendLog("Parsed UDS: " + (r.ok ? r.payloadHex() : r.error));
            }
        });
    }

    private void setBusy(boolean b) {
        busy = b;
        mainHandler.post(this::updateButtonStates);
    }

    private void updateButtonStates() {
        boolean conn = obd != null && obd.isConnected();
        boolean en = conn && !busy;
        btnConnect.setEnabled(!busy || conn);
        btnCheck.setEnabled(en);
        btnClearMrcc.setEnabled(en);
        btnClearAll.setEnabled(en);
        btnSysInit.setEnabled(en);
        btnRadarAim.setEnabled(en);
        btnAutoLoop.setEnabled(en);
        btnLiveRadar.setEnabled(en);
        btnSendRaw.setEnabled(en);
        btnStop.setEnabled(busy);
    }

    private void appendLog(String line) {
        String stamped;
        synchronized (rawLogBuffer) {
            stamped = "[" + tsFmt.format(new Date()) + "] " + line + "\n";
            rawLogBuffer.append(stamped);
        }
        mainHandler.post(() -> {
            tvLog.append(stamped);
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void copyLogToClipboard() {
        String text;
        synchronized (rawLogBuffer) { text = rawLogBuffer.toString(); }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("MazdaMRCCLog", text));
            Toast.makeText(this, "Raw log copied (" + text.length() + " chars)", Toast.LENGTH_SHORT).show();
        }
    }

    private void autoSaveLogQuiet(String label) {
        String text;
        synchronized (rawLogBuffer) { text = rawLogBuffer.toString(); }
        File dir = getExternalFilesDir(null);
        if (dir == null) return;
        File latest = new File(dir, "mrcc_latest.txt");
        try (FileOutputStream fos = new FileOutputStream(latest)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }

    private void saveAndShareLog() {
        String text;
        synchronized (rawLogBuffer) { text = rawLogBuffer.toString(); }
        String fname = "mrcc_log_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".txt";
        File dir = getExternalFilesDir(null);
        if (dir != null) {
            File out = new File(dir, fname);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
                appendLog("Saved log to: " + out.getAbsolutePath());
                Toast.makeText(this, "Saved: " + out.getName(), Toast.LENGTH_SHORT).show();
            } catch (IOException e) {
                appendLog("Save log failed: " + e.getMessage());
            }
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Mazda SBS/MRCC Raw Log " + fname);
        send.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(send, "Share Raw Log"));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        procs.cancel();
        obd.disconnect();
        worker.shutdownNow();
    }
}
