package io.github.fragtion.statusback;

import android.content.ContentResolver;
import android.provider.Settings;

enum MobileStyle {
    NR("statusback_style_5g", "5G 图标", "三星默认", "简洁 5G / 5G+", "紧凑 5G / 5G+",
        "普通 5G", "中国版 5G", "5G / 5G+", "中国版 5G / 5GA", "T-Mobile 5G / UC",
        "Verizon 5G / UW", "AT&T 5G / 5G+", "UScellular 5G / 5G+"),
    NR_STATE("statusback_style_5g_state", "5G 徽标切换", "跟随系统普通／增强 5G", "固定所选图标"),
    LTE("statusback_style_lte", "4G 图标", "三星默认", "LTE / LTE+", "4G / 4G+",
        "中国版 4G / 4G+", "拉美版 4G LTE / 4G LTE+", "韩国 KT LTE / LTE+",
        "T-Mobile 4G / 4G+", "Verizon 4G / 4G+", "AT&T 4G / 4G+", "UScellular 4G / 4G+"),
    SIGNAL("statusback_style_signal", "信号格样式", SignalStyle.labels()),
    VOICE("statusback_style_voice", "高清通话徽标", "三星默认", "三星 VoLTE 1／2（分开）", "三星 HD",
        "三星 VoLTE 1／2（合并）"),
    WIFI_CALLING("statusback_style_wifi_calling", "Wi-Fi 通话徽标", "三星默认", "三星 VoWiFi 1／2（分开）"),
    ROAMING("statusback_style_roaming", "漫游标识", "三星默认", "普通 R", "大号 R", "新版 R"),
    DATA_RADIO("statusback_style_data_radio", "状态栏载波信息", "关闭", "载波数量（双行）", "下行总带宽（双行）",
        "紧凑 · 载波数与带宽", "带频段 · 载波数、带宽与频段", "组网 · SA／NSA／NR-DC",
        "组网窄版 · 组网、载波数与频段");

    final String key;
    final String title;
    final String[] choices;

    MobileStyle(String key, String title, String... choices) {
        this.key = key;
        this.title = title;
        this.choices = choices;
    }

    int read(ContentResolver resolver) {
        if (StatusBackSettings.isFactoryDisplay(resolver)) return 0;
        int choice = Settings.Secure.getInt(resolver, key, 0);
        return choice >= 0 && choice < choices.length ? choice : 0;
    }
}
