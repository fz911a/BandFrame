package io.github.fragtion.statusback;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Iterator;
import java.util.UUID;

/** Checks the module directly, with Root actions available when requested. */
public final class DiagnosticsActivity extends Activity {
    static final String CARRIER_ONLY = "carrier_only";
    private static final long CHECK_TIMEOUT_MS = 3000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Button collect;
    private Button grant;
    private Button rootLog;
    private Button restart;
    private Button copy;
    private Button readServiceMode;
    private Button startCarrier;
    private Button reloadCarrier;
    private TextView status;
    private TextView report;
    private boolean busy;
    private String baseReport;
    private String restartReport;
    private String pendingNonce;
    private boolean broadcastRegistered;
    private boolean carrierOnly;
    private BandFrameUi ui;
    private final Runnable refreshAfterCarrierStart = this::requestReport;
    private enum RootAction { COLLECT, GRANT, RESTART, PHONE_PROCESS, START_CARRIER, RELOAD_CARRIER }
    private final BroadcastReceiver responses = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            JSONObject response = parseResponse(intent.getStringExtra(RuntimeStatus.PAYLOAD));
            if (isPendingResponse(response) && !isFinishing() && !isDestroyed()) {
                showLocalReport(R.string.diagnostics_live_response, response);
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        carrierOnly = getIntent().getBooleanExtra(CARRIER_ONLY, false);
        setTitle(carrierOnly ? R.string.carrier_title : R.string.diagnostics_title);
        if (getActionBar() != null) getActionBar().hide();
        ui = new BandFrameUi(this);
        try {
            RuntimeStatus.registerReceiver(this, responses, RuntimeStatus.PONG);
            broadcastRegistered = true;
        } catch (RuntimeException ignored) {
            // The Settings.Secure diagnostic path is still available.
        }

        LinearLayout layout = ui.column();
        layout.addView(pageHeader());
        status = ui.text("", 13, ui.accent, "sans-serif-medium");
        status.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        status.setBackground(ui.shape(ui.highlight, 12, Color.TRANSPARENT));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addBelow(layout, status, 12);

        collect = actionButton(carrierOnly ? R.string.carrier_refresh : R.string.diagnostics_collect,
            this::requestReport, true);
        copy = actionButton(R.string.diagnostics_copy, this::copyReport, false);
        addBelow(layout, buttonPair(collect, copy), 12);

        layout.addView(ui.heading(R.string.diagnostics_root_actions));
        if (carrierOnly) {
            startCarrier = actionButton(R.string.carrier_start, () -> run(RootAction.START_CARRIER), false);
            reloadCarrier = actionButton(R.string.carrier_reload, this::confirmCarrierReload, false);
            readServiceMode = actionButton(R.string.carrier_phone_diagnostics, () -> run(RootAction.PHONE_PROCESS), false);
            layout.addView(buttonPair(startCarrier, reloadCarrier));
            addBelow(layout, readServiceMode, 8);
        } else {
            grant = actionButton(R.string.diagnostics_grant, () -> run(RootAction.GRANT), false);
            rootLog = actionButton(R.string.diagnostics_root_log, () -> run(RootAction.COLLECT), false);
            restart = actionButton(R.string.diagnostics_restart_ui, this::confirmRestart, false);
            layout.addView(buttonPair(grant, rootLog));
            addBelow(layout, restart, 8);
        }

        layout.addView(ui.heading(carrierOnly ? R.string.carrier_details_title : R.string.diagnostics_report_title));
        report = ui.text("", carrierOnly ? 15 : 13, ui.text, "sans-serif");
        report.setHint(carrierOnly ? R.string.carrier_not_ready : R.string.diagnostics_report_hint);
        report.setHintTextColor(ui.muted);
        report.setBackground(ui.shape(ui.surface, 18, ui.outline));
        report.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(15));
        report.setLineSpacing(ui.dp(3), 1);
        if (!carrierOnly) report.setTypeface(Typeface.MONOSPACE);
        report.setTextIsSelectable(true);
        layout.addView(report, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (state != null) {
            report.setText(state.getString("report"));
            baseReport = state.getString("baseReport");
            restartReport = state.getString("restartReport");
        }
        updateButtons();
        ui.show(layout);
        if (carrierOnly) requestReport();
    }

    @Override protected void onResume() {
        super.onResume();
        updateButtons();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("report", report.getText().toString());
        out.putString("baseReport", baseReport);
        out.putString("restartReport", restartReport);
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (broadcastRegistered) unregisterReceiver(responses);
        super.onDestroy();
    }

    @Override public boolean onNavigateUp() {
        finish();
        return true;
    }

    private View pageHeader() {
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(15), ui.dp(14), ui.dp(15), ui.dp(15));
        card.setBackground(ui.shape(BandFrameUi.HEADER, 22, ui.dark ? ui.outline : Color.TRANSPARENT));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.ic_navigate_back);
        back.setColorFilter(BandFrameUi.ON_HEADER);
        back.setContentDescription(getText(R.string.navigate_back));
        back.setBackground(ui.ripple(0x2affffff, 13, Color.TRANSPARENT, 0x55ffffff));
        back.setOnClickListener(view -> finish());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48));
        backParams.setMarginEnd(ui.dp(10));
        toolbar.addView(back, backParams);

        TextView title = ui.text(getTitle(), 23, BandFrameUi.ON_HEADER, "sans-serif-medium");
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(toolbar);
        TextView help = ui.text(getText(carrierOnly ? R.string.carrier_help : R.string.diagnostics_help),
            13, BandFrameUi.ON_HEADER_MUTED, "sans-serif");
        addBelow(card, help, 10);
        return card;
    }

    private Button actionButton(int label, Runnable action, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        int enabledColor = primary ? (ui.dark ? BandFrameUi.HEADER : BandFrameUi.ON_HEADER) : ui.accent;
        button.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
            new int[] {ui.muted, enabledColor}));
        button.setMinHeight(ui.dp(48));
        button.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[] {-android.R.attr.state_enabled}, ui.shape(ui.background, 13, ui.outline));
        int fill = primary ? ui.accent : ui.surface;
        int ripple = primary ? (ui.dark ? 0x18000000 : 0x33ffffff) : ui.controlRipple;
        background.addState(new int[] {}, ui.ripple(fill, 13, primary ? Color.TRANSPARENT : ui.outline, ripple));
        button.setBackgroundTintList(null);
        button.setBackground(background);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private LinearLayout buttonPair(Button first, Button second) {
        boolean horizontal = ui.roomForColumns();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (!horizontal) {
            addBelow(row, first, 0);
            addBelow(row, second, 8);
            return row;
        }
        row.addView(first, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        params.setMarginStart(ui.dp(8));
        row.addView(second, params);
        return row;
    }

    private void addBelow(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = ui.dp(gap);
        parent.addView(child, params);
    }

    private boolean hasSettingsPermission() {
        return checkSelfPermission(MainActivity.PERM) == PackageManager.PERMISSION_GRANTED;
    }

    private void updateButtons() {
        collect.setEnabled(!busy);
        copy.setEnabled(!busy && report.length() > 0);
        if (carrierOnly) {
            startCarrier.setEnabled(!busy && MobileStyle.DATA_RADIO.read(getContentResolver()) != 0);
            reloadCarrier.setEnabled(startCarrier.isEnabled());
            readServiceMode.setEnabled(!busy);
            status.setVisibility(busy ? View.VISIBLE : View.GONE);
            return;
        }
        grant.setEnabled(!busy && !hasSettingsPermission());
        rootLog.setEnabled(!busy);
        restart.setEnabled(!busy);
        if (!busy) {
            status.setText(hasSettingsPermission()
                ? R.string.diagnostics_permission_ok : R.string.diagnostics_permission_missing);
        }
    }

    private void requestReport() {
        main.removeCallbacks(refreshAfterCarrierStart);
        if (!hasSettingsPermission()) {
            showLocalReport(R.string.diagnostics_request_failed, null);
            return;
        }
        pendingNonce = UUID.randomUUID().toString();
        boolean settingsSent = false;
        boolean broadcastSent = false;
        try {
            settingsSent = Settings.Secure.putString(getContentResolver(), RuntimeStatus.REQUEST, pendingNonce);
        } catch (RuntimeException ignored) {
            // Try the independent broadcast channel.
        }
        if (broadcastRegistered) {
            try {
                Intent ping = new Intent(RuntimeStatus.PING)
                    .setPackage("com.android.systemui")
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra(RuntimeStatus.REQUEST_ID, pendingNonce);
                sendBroadcast(ping, MainActivity.PERM);
                broadcastSent = true;
            } catch (RuntimeException ignored) {
                // An already posted Settings.Secure request can still receive an answer.
            }
        }
        if (!settingsSent && !broadcastSent) {
            showLocalReport(R.string.diagnostics_request_failed, null);
            return;
        }

        busy = true;
        status.setText(R.string.diagnostics_waiting);
        updateButtons();
        pollReport(SystemClock.elapsedRealtime() + CHECK_TIMEOUT_MS);
    }

    private void pollReport(long deadline) {
        if (pendingNonce == null || isFinishing() || isDestroyed()) return;
        JSONObject response = readResponse();
        if (isPendingResponse(response)) {
            showLocalReport(R.string.diagnostics_live_response, response);
        } else if (SystemClock.elapsedRealtime() < deadline) {
            main.postDelayed(() -> pollReport(deadline), 160);
        } else {
            showLocalReport(R.string.diagnostics_no_response, response);
        }
    }

    private boolean isPendingResponse(JSONObject response) {
        return pendingNonce != null && response != null && pendingNonce.equals(response.optString("request"));
    }

    private JSONObject readResponse() {
        try {
            return parseResponse(Settings.Secure.getString(getContentResolver(), RuntimeStatus.RESPONSE));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private JSONObject parseResponse(String raw) {
        if (raw == null || raw.length() > 10000) return null;
        try {
            JSONObject response = new JSONObject(raw);
            int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            return boot >= 0 && boot != response.optInt("boot", -1) ? null : response;
        } catch (JSONException | SecurityException e) {
            return null;
        }
    }

    private String reportHeader() {
        return getString(R.string.diagnostics_report_header, BuildConfig.VERSION_NAME,
            getString(hasSettingsPermission() ? R.string.diagnostics_permission_ok
                : R.string.diagnostics_permission_missing));
    }

    private void showLocalReport(int result, JSONObject response) {
        busy = false;
        pendingNonce = null;
        if (carrierOnly) {
            String value = result == R.string.diagnostics_live_response && response != null
                ? response.optString(RuntimeStatus.CARRIER_REPORT, getString(R.string.carrier_not_ready))
                : getString(result);
            report.setText(value);
            updateButtons();
            return;
        }
        StringBuilder output = new StringBuilder(reportHeader()).append(getText(result)).append('\n');
        if (restartReport != null) output.append(restartReport).append('\n');
        JSONObject rows = response == null ? null : response.optJSONObject("rows");
        if (rows != null) {
            if (result != R.string.diagnostics_live_response) {
                output.append(getText(R.string.diagnostics_previous_record)).append('\n');
            } else if (response.has("channel")) {
                output.append("回应通道：").append(response.optString("channel")).append('\n');
            }
            for (Iterator<String> keys = rows.keys(); keys.hasNext();) {
                String key = keys.next();
                output.append(key).append("：").append(rows.optString(key)).append('\n');
            }
            if (response.has(RuntimeStatus.CARRIER_REPORT)) {
                output.append('\n').append(response.optString(RuntimeStatus.CARRIER_REPORT)).append('\n');
            }
        }
        output.append('\n').append(getString(R.string.diagnostics_local_settings)).append('\n');
        for (MobileStyle style : MobileStyle.values()) {
            output.append(style.title).append("：")
                .append(style.choices[style.read(getContentResolver())]).append('\n');
        }
        baseReport = output.toString();
        report.setText(baseReport);
        updateButtons();
    }

    private void confirmRestart() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_restart_ui)
            .setMessage(R.string.diagnostics_restart_note)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.diagnostics_restart_ui, (dialog, which) -> run(RootAction.RESTART))
            .show();
    }

    private void confirmCarrierReload() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.carrier_reload)
            .setMessage(R.string.carrier_reload_note)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.carrier_reload, (dialog, which) -> run(RootAction.RELOAD_CARRIER))
            .show();
    }

    private void run(RootAction action) {
        main.removeCallbacks(refreshAfterCarrierStart);
        busy = true;
        status.setText(R.string.diagnostics_running);
        updateButtons();
        new Thread(() -> {
            RootDiagnostics.Result result;
            try {
                switch (action) {
                    case GRANT:
                        result = RootDiagnostics.grantSettings();
                        break;
                    case RESTART:
                        result = RootDiagnostics.restartSystemUi();
                        break;
                    case PHONE_PROCESS:
                        result = RootDiagnostics.collectPhoneProcess();
                        break;
                    case START_CARRIER:
                        result = RootDiagnostics.startCarrierWorker();
                        break;
                    case RELOAD_CARRIER:
                        result = RootDiagnostics.reloadCarrierWorker();
                        break;
                    default:
                        result = RootDiagnostics.collect();
                }
            } catch (IOException e) {
                result = new RootDiagnostics.Result(false, getString(R.string.diagnostics_root_error)
                    + "\n" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = new RootDiagnostics.Result(false, getString(R.string.diagnostics_interrupted));
            }
            RootDiagnostics.Result completed = result;
            runOnUiThread(() -> finishOperation(action, completed));
        }, "StatusBack-root").start();
    }

    private void finishOperation(RootAction action, RootDiagnostics.Result result) {
        if (isFinishing() || isDestroyed()) return;
        if (action == RootAction.RESTART && result.success) {
            restartReport = result.text;
            report.setText(restartReport);
            status.setText(R.string.diagnostics_waiting);
            main.postDelayed(this::requestReport, 2000);
            return;
        }
        busy = false;
        if (action == RootAction.PHONE_PROCESS || action == RootAction.START_CARRIER
                || action == RootAction.RELOAD_CARRIER) {
            report.setText(action == RootAction.PHONE_PROCESS
                ? reportHeader() + "\n" + result.text : result.text);
            updateButtons();
            if (action != RootAction.PHONE_PROCESS && result.success) {
                main.postDelayed(refreshAfterCarrierStart, 2000);
            }
            return;
        }
        if (action == RootAction.GRANT && result.success && hasSettingsPermission()) {
            Toast.makeText(this, R.string.diagnostics_permission_ok, Toast.LENGTH_SHORT).show();
        } else {
            String output = result.text.isEmpty() ? getString(R.string.diagnostics_no_output) : result.text;
            if (action == RootAction.COLLECT) {
                output = (baseReport == null ? reportHeader() : baseReport + "\n\n") + output;
            } else if (action == RootAction.GRANT) {
                output = getString(R.string.diagnostics_grant_failed) + "\n" + output;
            } else {
                restartReport = null;
                output = reportHeader() + output;
            }
            report.setText(output);
        }
        updateButtons();
    }

    private void copyReport() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), report.getText()));
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show();
        }
    }
}
