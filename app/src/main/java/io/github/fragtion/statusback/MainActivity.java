package io.github.fragtion.statusback;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Per-slot toggles for the status icons Samsung hides on the home status bar. */
public final class MainActivity extends Activity {
    static final String PERM = "android.permission.WRITE_SECURE_SETTINGS";
    private static final String[][] SLOTS = {
        {"ims_volte", "卡 1 · VoLTE / Wi-Fi 通话", "显示卡 1 的高清通话或 Wi-Fi 通话图标。"},
        {"ims_volte2", "卡 2 · VoLTE / Wi-Fi 通话", "显示卡 2 的高清通话或 Wi-Fi 通话图标。"},
        {"bluetooth", "蓝牙", "蓝牙开启时显示。"},
        {"bluetooth_connected", "蓝牙已连接", "连接蓝牙设备时显示。"},
        {"alarm_clock", "闹钟", "有已启用的闹钟时显示。"},
        {"mute", "静音或振动", "铃声处于静音或振动模式时显示。"},
        {"volume", "声音模式", "显示声音模式图标，支持情况取决于系统版本。"},
        {"zen", "免打扰", "免打扰模式生效时显示。"},
        {"rotate", "屏幕旋转锁定", "锁定屏幕方向时显示。"},
        {"hotspot", "移动热点", "移动热点开启时显示。"},
        {"bt_tethering", "蓝牙网络共享", "通过蓝牙共享网络时显示。"},
        {"data_saver", "流量节省", "开启流量节省时显示。"},
        {"location", "位置信息", "应用正在使用位置信息时显示。"},
        {"cast", "投屏（Smart View）", "正在投屏时显示。"},
        {"screen_record", "屏幕录制", "正在录屏时显示。"},
        {"connected_display", "外接显示器 / DeX", "连接外接显示器时显示。"},
        {"satellite", "卫星连接", "卫星连接启用时显示。"},
        {"camera", "摄像头正在使用", "应用正在使用摄像头时显示。"},
        {"microphone", "麦克风正在使用", "应用正在使用麦克风时显示。"},
        {"sensors_off", "传感器已关闭", "关闭传感器时显示。"},
    };

    private final List<Switch> switches = new ArrayList<>();
    private final EnumMap<MobileStyle, View> styleRows = new EnumMap<>(MobileStyle.class);
    private final EnumMap<MobileStyle, TextView> styleValues = new EnumMap<>(MobileStyle.class);
    private TextView banner;
    private TextView factorySummary;
    private Switch carrierAccent;
    private boolean binding;
    private BandFrameUi ui;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getActionBar() != null) getActionBar().hide();
        setTitle(R.string.app_name);
        ui = new BandFrameUi(this);

        LinearLayout root = ui.column();
        root.addView(brandHeader());

        banner = ui.text(getText(R.string.permission_required), 13, ui.text, "sans-serif-medium");
        banner.setPadding(dp(14), dp(12), dp(14), dp(12));
        banner.setBackground(ui.ripple(ui.highlight, 14, ui.outline, ui.controlRipple));
        banner.setVisibility(View.GONE);
        banner.setFocusable(true);
        banner.setOnClickListener(view -> openDiagnostics(false));
        addWithTopGap(root, banner, 12);

        boolean twoColumns = ui.roomForColumns();
        LinearLayout shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(twoColumns ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        addShortcut(shortcuts, shortcut(R.string.carrier_title, R.string.carrier_summary,
            R.drawable.ic_carrier_overview, true), twoColumns, false);
        addShortcut(shortcuts, shortcut(R.string.diagnostics_title, R.string.diagnostics_summary,
            R.drawable.ic_module_diagnostics, false), twoColumns, true);
        addWithTopGap(root, shortcuts, 12);

        root.addView(ui.heading(R.string.carrier_settings_title));
        LinearLayout carrier = ui.panel();
        addRow(carrier, styleRow(MobileStyle.DATA_RADIO));
        addRow(carrier, carrierAccentRow());
        root.addView(carrier);

        addStyleGroup(root, R.string.mobile_styles, MobileStyle.NR, MobileStyle.NR_STATE,
            MobileStyle.LTE, MobileStyle.SIGNAL, MobileStyle.ROAMING);
        addHelp(root, R.string.style_help);
        addStyleGroup(root, R.string.call_styles_title, MobileStyle.VOICE, MobileStyle.WIFI_CALLING);
        addHelp(root, R.string.wifi_calling_help);

        root.addView(ui.heading(R.string.restore_icons));
        LinearLayout restore = ui.panel();
        for (String[] slot : SLOTS) addRow(restore, slotRow(slot[0], slot[1], slot[2]));
        root.addView(restore);

        root.addView(ui.heading(R.string.reset_settings_title));
        LinearLayout reset = ui.panel();
        LinearLayout factory = settingsRow();
        factorySummary = new TextView(this);
        factorySummary.setTextColor(ui.muted);
        addRowText(factory, getString(R.string.factory_display_title), factorySummary);
        addArrow(factory);
        factory.setFocusable(true);
        factory.setOnClickListener(view -> confirmFactoryDisplay());
        addRow(reset, factory);
        root.addView(reset);
        ui.show(root);
    }

    private View brandHeader() {
        LinearLayout card = ui.column();
        card.setPadding(dp(19), dp(21), dp(19), dp(19));
        card.setBackground(ui.shape(BandFrameUi.HEADER, 23, ui.dark ? ui.outline : Color.TRANSPARENT));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        ColorMatrix grayscale = new ColorMatrix();
        grayscale.setSaturation(0);
        logo.setColorFilter(new ColorMatrixColorFilter(grayscale));
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        logoParams.setMarginEnd(dp(11));
        row.addView(logo, logoParams);
        TextView title = ui.text(getText(R.string.app_name), 31, BandFrameUi.ON_HEADER, "sans-serif-black");
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row);

        TextView subtitle = ui.text(getText(R.string.home_subtitle), 14, BandFrameUi.ON_HEADER, "sans-serif");
        addWithTopGap(card, subtitle, 10);
        TextView version = ui.text(versionName(), 12, BandFrameUi.ON_HEADER_MUTED, "monospace");
        addWithTopGap(card, version, 4);
        return card;
    }

    private View shortcut(int title, int description, int icon, boolean carrierOnly) {
        LinearLayout tile = ui.column();
        tile.setPadding(dp(14), dp(14), dp(14), dp(13));
        tile.setBackground(ui.ripple(carrierOnly ? ui.highlight : ui.surface, 19, ui.outline, ui.controlRipple));
        tile.setFocusable(true);
        tile.setOnClickListener(view -> openDiagnostics(carrierOnly));
        ImageView symbol = new ImageView(this);
        symbol.setImageResource(icon);
        symbol.setColorFilter(ui.accent);
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(symbol, new LinearLayout.LayoutParams(dp(23), dp(23)));
        addWithTopGap(tile, ui.text(getText(title), 15, ui.text, "sans-serif-medium"), 9);
        addWithTopGap(tile, ui.text(getText(description), 12, ui.muted, "sans-serif"), 3);
        return tile;
    }

    private void openDiagnostics(boolean carrierOnly) {
        startActivity(new Intent(this, DiagnosticsActivity.class)
            .putExtra(DiagnosticsActivity.CARRIER_ONLY, carrierOnly));
    }

    private void addShortcut(LinearLayout shortcuts, View tile, boolean twoColumns, boolean second) {
        if (!twoColumns) {
            addWithTopGap(shortcuts, tile, second ? 8 : 0);
            return;
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (second) params.setMarginStart(dp(8));
        shortcuts.addView(tile, params);
    }

    private void addStyleGroup(LinearLayout root, int title, MobileStyle... styles) {
        root.addView(ui.heading(title));
        LinearLayout group = ui.panel();
        for (MobileStyle style : styles) addRow(group, styleRow(style));
        root.addView(group);
    }

    private void addHelp(LinearLayout root, int description) {
        TextView help = ui.text(getText(description), 12, ui.muted, "sans-serif");
        help.setPadding(dp(4), dp(7), dp(4), 0);
        root.addView(help);
    }

    private void addWithTopGap(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(gap);
        parent.addView(child, params);
    }

    private String versionName() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "";
        }
    }

    private int dp(float value) {
        return ui.dp(value);
    }

    private void addRow(LinearLayout card, View row) {
        if (card.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(ui.outline);
            LinearLayout.LayoutParams dividerLayout = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            dividerLayout.setMarginStart(dp(16));
            dividerLayout.setMarginEnd(dp(16));
            card.addView(divider, dividerLayout);
        }
        card.addView(row);
    }

    private LinearLayout settingsRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setMinimumHeight(dp(62));
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
            row.setBackgroundResource(background.resourceId);
        }
        return row;
    }

    private void addRowText(LinearLayout row, String name, TextView subtitle) {
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextAppearance(android.R.style.TextAppearance_DeviceDefault_Medium);
        t.setTextSize(15);
        t.setTextColor(ui.text);
        subtitle.setTextSize(13);
        subtitle.setPadding(0, dp(3), 0, 0);
        text.addView(t);
        text.addView(subtitle);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    private View styleRow(MobileStyle style) {
        LinearLayout row = settingsRow();
        TextView value = new TextView(this);
        value.setTextColor(ui.muted);
        addRowText(row, style.title, value);
        addArrow(row);
        row.setFocusable(true);
        row.setOnClickListener(v -> chooseStyle(style));
        styleRows.put(style, row);
        styleValues.put(style, value);
        return row;
    }

    private void addArrow(LinearLayout row) {
        TextView arrow = ui.text("›", 24, ui.accent, "sans-serif");
        arrow.setPaddingRelative(dp(10), 0, 0, 0);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow);
    }

    private Switch settingSwitch(String title) {
        Switch control = new Switch(this);
        control.setContentDescription(title);
        control.setThumbTintList(ui.switchThumb());
        control.setTrackTintList(ui.switchTrack());
        control.setShowText(false);
        return control;
    }

    private View slotRow(String slot, String name, String desc) {
        LinearLayout row = settingsRow();
        TextView description = new TextView(this);
        description.setText(desc);
        description.setTextColor(ui.muted);
        addRowText(row, name, description);
        Switch sw = settingSwitch(name);
        sw.setTag(slot);
        sw.setOnCheckedChangeListener((btn, on) -> { if (!binding) save(); });
        switches.add(sw);
        row.addView(sw);
        row.setOnClickListener(x -> sw.toggle());
        return row;
    }

    private View carrierAccentRow() {
        LinearLayout row = settingsRow();
        String title = getString(R.string.carrier_accent_title);
        TextView description = new TextView(this);
        description.setText(R.string.carrier_accent_summary);
        description.setTextColor(ui.muted);
        addRowText(row, title, description);
        carrierAccent = settingSwitch(title);
        carrierAccent.setOnCheckedChangeListener((button, checked) -> {
            if (binding) return;
            try {
                if (StatusBackSettings.setCarrierAccentEnabled(getContentResolver(), checked)) return;
                Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            } catch (SecurityException e) {
                banner.setVisibility(View.VISIBLE);
                Toast.makeText(this, R.string.permission_missing, Toast.LENGTH_SHORT).show();
            }
            loadSwitches();
        });
        row.addView(carrierAccent);
        row.setOnClickListener(view -> carrierAccent.toggle());
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean ok = checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
        banner.setVisibility(ok ? View.GONE : View.VISIBLE);
        refreshControls();
        CarrierBootReceiver.startWhenEnabled(this, null);
    }

    private void refreshControls() {
        loadSwitches();
        for (MobileStyle style : MobileStyle.values()) updateStyleButton(style);
        updateFactorySummary();
    }

    private void updateFactorySummary() {
        factorySummary.setText(StatusBackSettings.isFactoryDisplay(getContentResolver())
            ? R.string.factory_display_active : R.string.factory_display_summary);
    }

    private void confirmFactoryDisplay() {
        if (StatusBackSettings.isFactoryDisplay(getContentResolver())) {
            Toast.makeText(this, R.string.factory_display_active, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.factory_display_title)
            .setMessage(R.string.factory_display_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.factory_display_action, (dialog, button) -> restoreFactoryDisplay())
            .show();
    }

    private void restoreFactoryDisplay() {
        try {
            if (StatusBackSettings.restoreFactoryDisplay(getContentResolver())) {
                refreshControls();
                Toast.makeText(this, R.string.factory_display_active, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            }
        } catch (SecurityException e) {
            banner.setVisibility(View.VISIBLE);
            Toast.makeText(this, R.string.permission_missing, Toast.LENGTH_SHORT).show();
        }
    }

    private void loadSwitches() {
        String cur = StatusBackSettings.restoreSlots(getContentResolver());
        Set<String> on = new HashSet<>();
        for (String p : cur.split(",")) {
            if (!p.trim().isEmpty()) on.add(p.trim());
        }
        binding = true;
        for (Switch sw : switches) sw.setChecked(on.contains((String) sw.getTag()));
        carrierAccent.setChecked(StatusBackSettings.isCarrierAccentEnabled(getContentResolver()));
        binding = false;
    }

    private void chooseStyle(MobileStyle style) {
        new AlertDialog.Builder(this)
            .setTitle(style.title)
            .setSingleChoiceItems(style.choices, style.read(getContentResolver()), (dialog, choice) -> {
                try {
                    if (choice == style.read(getContentResolver())
                            || StatusBackSettings.save(getContentResolver(), style.key, Integer.toString(choice))) {
                        refreshControls();
                        if (style == MobileStyle.DATA_RADIO && choice != 0) {
                            CarrierBootReceiver.startWhenEnabled(this, null);
                        }
                    } else {
                        Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
                    }
                } catch (SecurityException e) {
                    banner.setVisibility(View.VISIBLE);
                    Toast.makeText(this, R.string.permission_missing, Toast.LENGTH_SHORT).show();
                }
                dialog.dismiss();
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private void updateStyleButton(MobileStyle style) {
        String choice = style.choices[style.read(getContentResolver())];
        styleValues.get(style).setText(choice);
        styleRows.get(style).setContentDescription(getString(R.string.style_button, style.title, choice));
    }

    private void save() {
        String joined = "";
        for (Switch sw : switches) {
            if (sw.isChecked()) {
                if (joined.length() > 0) joined += ",";
                joined += (String) sw.getTag();
            }
        }
        try {
            if (!StatusBackSettings.save(getContentResolver(), StatusBackSettings.SLOTS_KEY, joined)) {
                loadSwitches();
                Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            } else {
                updateFactorySummary();
            }
        } catch (SecurityException e) {
            loadSwitches();
            banner.setVisibility(View.VISIBLE);
            Toast.makeText(this, R.string.permission_missing, Toast.LENGTH_SHORT).show();
        }
    }
}
