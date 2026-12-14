package io.github.fragtion.statusback;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Selects a matching Samsung drawable without changing the SIM layout. */
enum SignalStyle {
    DEFAULT("三星默认", 0, ""),
    ROUNDED("圆角信号格（单卡和双卡）", 0, ""),
    SAMSUNG_FOUR("三星原厂四格（单卡和双卡）", 4, ""),
    SAMSUNG_FIVE("三星原厂五格（单卡和双卡）", 5, "5level_"),
    SPRINT_FIVE("Sprint 原厂五格（单卡）", 5, "sprint_");

    private static final String PREFIX = "stat_sys_signal_";
    private static final Pattern SINGLE = Pattern.compile(PREFIX + "(?:(5level|sprint)_)?([0-5])");
    private static final Pattern STACKED = Pattern.compile(PREFIX + "(5bar_)?dual([12])_([0-5]|null)");

    final String label;
    private final int bars;
    private final String singlePrefix;

    SignalStyle(String label, int bars, String singlePrefix) {
        this.label = label;
        this.bars = bars;
        this.singlePrefix = singlePrefix;
    }

    static String[] labels() {
        SignalStyle[] styles = values();
        String[] labels = new String[styles.length];
        for (int i = 0; i < labels.length; i++) labels[i] = styles[i].label;
        return labels;
    }

    boolean appliesToStacked() {
        return this == ROUNDED || this == SAMSUNG_FOUR || this == SAMSUNG_FIVE;
    }

    String drawable(String source, boolean stacked) {
        if (bars == 0 || (stacked && !appliesToStacked())) return null;
        if (stacked) {
            if (source.equals(PREFIX + "4bar_dual_null") || source.equals(PREFIX + "5bar_dual_null")) {
                return PREFIX + bars + "bar_dual_null";
            }
            Matcher match = STACKED.matcher(source);
            if (!match.matches()) return null;
            String level = match.group(3);
            if (!level.equals("null")) {
                level = scaledLevel(Integer.parseInt(level), match.group(1) == null ? 4 : 5);
                if (level == null) return null;
            }
            return PREFIX + (bars == 5 ? "5bar_" : "") + "dual" + match.group(2) + "_" + level;
        }
        if (source.equals(PREFIX + "null_4") || source.equals(PREFIX + "null_5")) {
            return this == SPRINT_FIVE ? null : PREFIX + "null_" + bars;
        }
        Matcher match = SINGLE.matcher(source);
        if (!match.matches()) return null;
        String level = scaledLevel(Integer.parseInt(match.group(2)), match.group(1) == null ? 4 : 5);
        return level == null ? null : PREFIX + singlePrefix + level;
    }

    private String scaledLevel(int level, int sourceBars) {
        if (level > sourceBars) return null;
        return Integer.toString(Math.round(level * bars / (float) sourceBars));
    }
}
