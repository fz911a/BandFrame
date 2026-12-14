package io.github.fragtion.statusback;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** The serving LTE and NR component carriers reported for one data subscription. */
final class CarrierChannels {
    private final List<Carrier> carriers = new ArrayList<>();
    private int lte;
    private int nr;
    private int nrDcCarriers;
    private long downlinkKhz;
    private boolean missingBandwidth;
    private boolean incompleteCarriers;
    private boolean standaloneNr;

    void add(boolean isNr, boolean primary, int band, int downlinkKhz) {
        carriers.add(new Carrier(isNr, primary, band, downlinkKhz));
        if (isNr) nr++;
        else lte++;
        if (hasBandwidth(downlinkKhz)) this.downlinkKhz += downlinkKhz;
        else missingBandwidth = true;
    }

    static boolean hasBandwidth(int khz) {
        return khz > 0 && khz != Integer.MAX_VALUE;
    }

    void markIncompleteBandwidth() {
        missingBandwidth = true;
        incompleteCarriers = true;
    }

    void setNrDcCarriers(int count) {
        if (count > 0 && count < nr) nrDcCarriers = count;
    }

    void setStandaloneNr(boolean standaloneNr) {
        this.standaloneNr = standaloneNr && nr > 0 && lte == 0;
    }

    Badge countBadge() {
        if (carriers.isEmpty()) return null;
        if (carriers.size() == 1) return new Badge("P", "CC", "PCC");
        if (lte > 0 && nr > 0) return new Badge("L" + lte, "N" + nr, "L" + lte + "+N" + nr);
        String count = Integer.toString(carriers.size());
        return new Badge(count, "CC", count + "CC");
    }

    Badge bandwidthBadge() {
        if (carriers.isEmpty()) return null;
        if (downlinkKhz == 0 || missingBandwidth) return new Badge("—", "MHz", "下行总带宽未完整上报");
        String bandwidth = mhz(downlinkKhz);
        return new Badge(bandwidth, "MHz", bandwidth + " MHz");
    }

    Badge compactBadge(boolean includeBands) {
        Badge count = countBadge();
        if (count == null) return null;
        Badge width = bandwidthBadge();
        String compactCount = count.label.replace("+", "");
        String compactWidth = missingBandwidth ? "—" : width.top + "M";
        String label = count.label + "，" + width.label;

        if (includeBands) {
            boolean onlyNr = lte == 0;
            boolean mixed = lte > 0 && nr > 0;
            Carrier first = preferredCarrier(onlyNr, null);
            Carrier second = preferredCarrier(mixed || onlyNr, mixed ? null : first);
            String row = first.badgeBand();
            if (second != null) row += "·" + second.badgeBand();
            return new Badge(compactCount + "·" + compactWidth, row, label + "，所选载波 " + row, 32);
        }

        return new Badge(compactCount, compactWidth, label);
    }

    Badge networkBadge(boolean compact) {
        Badge badge = compactBadge(true);
        if (badge == null || nr == 0) return badge;

        String mode;
        if (nrDcCarriers > 0) mode = "NR-DC";
        else if (lte > 0) mode = "NSA";
        else if (standaloneNr) mode = "SA";
        else return badge;

        String frequency = frequencyLabel(mode.equals("SA"));
        String suffix = frequency.isEmpty() ? "" : " " + frequency;
        return new Badge(mode + " " + badge.top, badge.bottom + suffix,
            mode + "，" + badge.label + suffix, compact ? 34 : 50, mode.length(), frequency.length());
    }

    private String frequencyLabel(boolean showSub6) {
        boolean sub6 = showSub6 && !incompleteCarriers;
        for (Carrier carrier : carriers) {
            if (!carrier.nr) continue;
            if (carrier.band >= 257 && carrier.band <= ServiceModeSample.MAX_NR_BAND) return "mmW";
            sub6 &= isSub6Band(carrier.band);
        }
        return sub6 ? "Sub6" : "";
    }

    // TS 38.101-1, table 5.2-1: downlink operating bands wholly below 6 GHz.
    private static boolean isSub6Band(int band) {
        switch (band) {
            case 1: case 2: case 3: case 5: case 7: case 8: case 12: case 13: case 14:
            case 18: case 20: case 24: case 25: case 26: case 28: case 29: case 30: case 31:
            case 34: case 38: case 39: case 40: case 41: case 46: case 47: case 48:
            case 50: case 51: case 53: case 54: case 65: case 66: case 67: case 68:
            case 70: case 71: case 72: case 74: case 75: case 76: case 77: case 78: case 79:
            case 85: case 87: case 88: case 90: case 91: case 92: case 93: case 94:
            case 100: case 101: case 105: case 106: case 109: case 110:
                return true;
            default:
                return false;
        }
    }

    private Carrier preferredCarrier(boolean nr, Carrier excluded) {
        Carrier best = null;
        for (Carrier carrier : carriers) {
            if (carrier.nr != nr || carrier == excluded) continue;
            if (best == null || carrier.ranksAbove(best, excluded == null)) best = carrier;
        }
        return best;
    }

    String describe() {
        if (carriers.isEmpty()) return "系统暂未报告 LTE／NR 服务载波。";
        StringBuilder result = new StringBuilder("服务载波 ").append(carriers.size()).append(" CC");
        if (lte > 0 && nr > 0) {
            result.append("（LTE ").append(lte).append(" + NR ").append(nr).append("，双连接）");
        } else {
            result.append(nr > 0 ? "（NR）" : "（LTE）");
        }
        if (lte > 1) result.append("\nLTE 载波聚合 ").append(lte).append(" CC");
        int mainNr = nr - nrDcCarriers;
        if (mainNr > 1) result.append("\nNR 载波聚合 ").append(mainNr).append(" CC");
        if (nrDcCarriers > 0) {
            result.append("\nNR-DC · 副小区组 ").append(nrDcCarriers).append(" CC");
        }
        if (lte <= 1 && nr <= 1) result.append("\n已报告载波中未见同制式聚合");
        result.append("\n下行带宽 ");
        if (downlinkKhz == 0) result.append("未上报");
        else if (missingBandwidth) result.append("已知合计 ").append(mhz(downlinkKhz)).append(" MHz（部分载波带宽未知）");
        else result.append("合计 ").append(mhz(downlinkKhz)).append(" MHz");

        for (Carrier carrier : carriers) {
            result.append('\n').append(carrier.primary ? "主载波" : "辅载波").append(" · ")
                .append(carrier.nr ? "NR " : "LTE ");
            String band = carrier.bandName();
            result.append(band.isEmpty() ? "频段未知" : band);
            if (hasBandwidth(carrier.downlinkKhz)) {
                result.append(" · ").append(mhz(carrier.downlinkKhz)).append(" MHz");
            } else {
                result.append(" · 带宽未知");
            }
        }
        return result.toString();
    }

    private static String mhz(long khz) {
        return BigDecimal.valueOf(khz, 3).stripTrailingZeros().toPlainString();
    }

    static final class Badge {
        final String top;
        final String bottom;
        final String label;
        final int maxTextWidthDp;
        final int accentPrefixLength;
        final int accentSuffixLength;

        Badge(String top, String bottom, String label) {
            this(top, bottom, label, 18);
        }

        Badge(String top, String bottom, String label, int maxTextWidthDp) {
            this(top, bottom, label, maxTextWidthDp, 0, 0);
        }

        Badge(String top, String bottom, String label, int maxTextWidthDp,
                int accentPrefixLength, int accentSuffixLength) {
            this.top = top;
            this.bottom = bottom;
            this.label = label;
            this.maxTextWidthDp = maxTextWidthDp;
            this.accentPrefixLength = accentPrefixLength;
            this.accentSuffixLength = accentSuffixLength;
        }
    }

    private static final class Carrier {
        final boolean nr;
        final boolean primary;
        final int band;
        final int downlinkKhz;

        Carrier(boolean nr, boolean primary, int band, int downlinkKhz) {
            this.nr = nr;
            this.primary = primary;
            this.band = band;
            this.downlinkKhz = downlinkKhz;
        }

        String bandName() {
            return band > 0 && band <= ServiceModeSample.MAX_NR_BAND ? (nr ? "n" : "B") + band : "";
        }

        String badgeBand() {
            String name = bandName();
            return name.isEmpty() ? (nr ? "n?" : "B?") : name;
        }

        boolean ranksAbove(Carrier other, boolean preferPrimary) {
            if (primary != other.primary) return primary == preferPrimary;
            int bandwidth = hasBandwidth(downlinkKhz) ? downlinkKhz : 0;
            int otherBandwidth = hasBandwidth(other.downlinkKhz) ? other.downlinkKhz : 0;
            return bandwidth > otherBandwidth;
        }
    }
}
