package io.github.fragtion.statusback;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** LTE and NR carrier readings from one Samsung ServiceMode screen. */
final class ServiceModeSample {
    private static final int MAX_CARRIERS = 32;
    static final int MAX_NR_BAND = 263;
    private static final Pattern SLOT = pattern("^Slot\\s+([12])\\s+with\\s+DDS$");
    private static final Pattern QUERIED_SLOT = pattern("\\bSlot\\s+([12])\\b");
    private static final Pattern NON_DATA_SLOT = pattern("\\b(?:without|with\\s+(?:no|not))\\b");
    private static final Pattern NR_PRIMARY_BAND = pattern("^NR[_ ]BAND\\b");
    private static final Pattern NR_PRIMARY_BW = pattern("^NR[_ ]BW\\b");
    private static final Pattern DIAGNOSTIC_FIELD = pattern("^(NR[_ ]BAND|NR[_ ]BW|LTE BAND|LTE DL BW)\\b");
    private static final Pattern SLOT_OPTION = pattern(
        "^\\[\\s*([12])\\s*\\]\\s*(?:STACK|SIM(?:\\s+SLOT)?|SLOT)"
            + "\\s*[:#-]?\\s*([12])(?:\\s+INFORMATION)?"
            + "(?:\\s*(?:WITH\\s+DDS|\\(\\s*DDS\\s*\\)))?$");
    private static final Pattern BASIC_INFORMATION = pattern("^BASIC\\s+INFORMATION\\b.*$");
    private static final Pattern NUMBERED_OPTION = pattern("^\\[\\s*([12])\\s*\\]");
    private static final Pattern BASIC_SIM_OPTION = pattern("^SIM\\s*([12])\\b");
    private static final Pattern UNAVAILABLE_SIM_OPTION = pattern("^SIM\\s+NOT\\b");
    private static final Pattern SCREEN_HINT = pattern(
        "^\\s*(?:\\[\\s*[0-9]{1,2}\\s*\\].*|(?:SELECT|SIM|SLOT|STACK|BASIC INFORMATION|SERVICE[ _-]*MODE|"
            + "NO SERVICE|PLEASE WAIT|NOT AVAILABLE|END SERVICE MODE)\\b.*)$");
    private static final Pattern SCREEN_HINT_LABEL = pattern(
        "\\b(?:SELECT|SIM[12]?|SLOT|STACK|BASIC|SERVICE|MODE|NO|PLEASE|WAIT|NOT|AVAILABLE|END|"
            + "WITH|WITHOUT|DDS|PRIMARY|SECONDARY|DETAILS|STATUS|LTE|NR|MENU|INFORMATION)\\b");
    private static final Pattern LTE_BAND = pattern("(?<![A-Za-z0-9])BAND[ \\t]*:?[ \\t]*B?(\\d{1,3})\\b");
    private static final Pattern NR_BAND = pattern(
        "(?<![A-Za-z0-9])BAND[ \\t\\[\\]():=]*n?[ \\t]*(\\d{1,3})(?![0-9])");
    private static final Pattern BW = pattern("(?<![A-Za-z0-9])BW(?:[ \\t]+DL)?[ \\t\\[\\]():=]*(\\d{1,4}(?:\\.\\d{1,3})?)(?![\\d.])(?:[ \\t]*MHz)?");
    private static final Pattern LTE_SECONDARY = pattern("^(?:LTE[ _-]+)?(?:CA[- ](?:Add|Act(?:ive)?)\\s*\\(S(\\d{1,2})\\)|(?:SCC|SCELL)[ _-]*(\\d{1,2}))(?:(?![A-Za-z0-9])|(?=BAND\\b))");
    private static final Pattern NR_SECONDARY = pattern("^NR[ _-]+(?:CA[- ](?:Add|Act(?:ive)?)\\s*\\(S(\\d{1,2})\\)|(?:SCC|SCELL|S)[ _-]*(\\d{1,2}))(?![A-Za-z0-9])");
    private static final Pattern NR_SCC_HEADER = pattern(
        "^NR[ _-]+(?:(?:SA|NSA)[ _-]+)?(?:ADD|ACT(?:IVE)?)[ _-]+CA[ _-]+SCC[ _-]+ID\\b");
    private static final Pattern SCC_ID = pattern("^[ \\t\\[\\]():=#]*(\\d{1,2})\\b");
    private static final Pattern SA_SECTION = pattern("^NR[ _-]+SA[ _-]+(?:CA|ADD|ACT(?:IVE)?|UL)\\b");
    private static final Pattern SERVING_NR = pattern("^SERVING[ \\t]+PLMN\\b.*-\\s*NR5G\\b");
    private static final Pattern NR_UL_SCC_HEADER = pattern("^NR[ _-]+(?:SA|NSA)[ _-]+UL[ _-]+SCC\\b");
    private static final Pattern BANDWIDTH_ROW = pattern("^(?:BAND|BW(?:[ \\t]+DL)?)(?![A-Za-z_])");
    private static final Pattern SCC_ARFCN = pattern("^NR[_ ]?ARFCN[ \\t:=]+(\\d{1,7})\\b");
    private static final Pattern SCC_PCI = pattern("\\bPCI[ \\t:=]+(\\d{1,4})\\b");
    private static final Pattern PRIMARY_NR_ARFCN = pattern("^NR[_ ]ARFCN\\s*:\\s*(\\d{1,7})\\b");
    private static final Pattern PRIMARY_NR_PCI = pattern("^NR[_ ]PCI\\s*:\\s*(\\d{1,4})\\b");
    private static final Pattern DC_TABLE_HEADER = pattern("^(NR|EN)[ -]?DC\\s+BAND\\s*/\\s*BW\\b");
    private static final Pattern DC_TABLE_ROW = pattern(
        "^(PSCELL|PS|P\\d{0,2}|S\\d{1,2})\\s+n?(\\d{1,3})\\s*/\\s*"
            + "(\\d{1,4}(?:\\.\\d{1,3})?)\\s*MHz\\s+(\\d{1,7})\\s+(\\d{1,4})\\s+(DU|DL|UL|D|U)\\b");
    private static final Pattern CA_MARKER = pattern("\\b(?:CA|SCC|SCELL|(?:NR|EN)[ -]?DC)\\b");
    private static final Pattern CA_LABEL = pattern(
        "\\b(?:NR|LTE|SA|NSA|ADD|ACT|ACTIVE|DEACT|INACTIVE|CONFIG|CA|SCC|SCELL|ID|UL|DL|NRDC|ENDC)\\b");

    final int slot;
    final List<Reading> readings;
    final boolean incomplete;
    final int nrDcCarriers;
    final boolean standaloneNr;

    private ServiceModeSample(int slot, List<Reading> readings, boolean incomplete,
            int nrDcCarriers, boolean standaloneNr) {
        this.slot = slot;
        this.readings = readings;
        this.incomplete = incomplete;
        this.nrDcCarriers = nrDcCarriers;
        this.standaloneNr = standaloneNr;
    }

    static ServiceModeSample parse(byte[] frame) {
        return parseScreen(decodeScreen(frame));
    }

    static String decodeScreen(byte[] frame) {
        if (frame == null || frame.length / 34 > 102) return "";
        StringBuilder screen = new StringBuilder(frame.length);
        for (int row = 0; row + 34 <= frame.length; row += 34) {
            for (int i = row + 2; i < row + 34; i++) {
                if (frame[i] != 0) screen.append((char) (frame[i] & 0xff));
            }
            screen.append('\n');
        }
        return screen.toString();
    }

    static char menuKeyForSlot(String screen, int slot) {
        if (slot < 0 || slot > 1) return 0;
        String[] rows = screen.split("\\R");
        boolean basicInformation = false;
        char[] basicKeys = new char[2];
        boolean[] unavailableKeys = new boolean[2];
        char key = 0;
        for (String row : rows) {
            String raw = row.trim();
            String text = normalizeRow(row);
            basicInformation |= BASIC_INFORMATION.matcher(raw).matches()
                || BASIC_INFORMATION.matcher(text).matches();
            Matcher numbered = NUMBERED_OPTION.matcher(raw);
            if (numbered.find()) {
                char candidate = numbered.group(1).charAt(0);
                String label = screenLabel(raw.substring(numbered.end()));
                if (UNAVAILABLE_SIM_OPTION.matcher(label).find()) {
                    unavailableKeys[candidate - '1'] = true;
                    continue;
                }
                Matcher sim = BASIC_SIM_OPTION.matcher(label);
                if (sim.find()) {
                    int index = sim.group(1).charAt(0) - '1';
                    if (basicKeys[index] != 0 && basicKeys[index] != candidate) return 0;
                    basicKeys[index] = candidate;
                }
            }
            Matcher option = SLOT_OPTION.matcher(text);
            if (option.matches() && option.group(2).charAt(0) == '1' + slot) {
                char candidate = option.group(1).charAt(0);
                if (key != 0 && candidate != key) return 0;
                key = candidate;
            }
        }
        if (basicInformation) {
            // An unavailable SIM can occupy the other menu entry without a slot label.
            char target = basicKeys[slot] != 0 ? basicKeys[slot] : key;
            if (target == 0 || unavailableKeys[target - '1']) return 0;
            char other = basicKeys[1 - slot];
            if (other == target) return 0;
            if (other != 0 || unavailableKeys[1 - (target - '1')]) return target;
        }
        return key;
    }

    static String screenHint(String screen) {
        List<String> hints = new ArrayList<>();
        int nonemptyRows = 0;
        boolean hasCarrierFields = false;
        for (String row : screen.split("\\R")) {
            String value = row.trim();
            if (value.isEmpty()) continue;
            nonemptyRows++;
            String upper = value.toUpperCase(Locale.ROOT);
            hasCarrierFields |= upper.startsWith("NR_BAND") || upper.startsWith("NR_BW")
                || upper.startsWith("LTE RRC") || upper.startsWith("LTE BAND");
            if (hints.size() >= 5 || !SCREEN_HINT.matcher(value).matches()) continue;
            Matcher numbered = NUMBERED_OPTION.matcher(value);
            String hint = numbered.find() ? numbered.group() + " " + screenLabel(value.substring(numbered.end()))
                : screenLabel(value);
            if (!hint.isEmpty()) hints.add(hint.trim());
        }
        return "文本行 " + nonemptyRows + "，载波字段 " + (hasCarrierFields ? "有" : "无")
            + "，页面提示 " + (hints.isEmpty() ? "无" : String.join(" / ", hints));
    }

    private static String screenLabel(String row) {
        // Read only known page labels, preserving the boundaries around control bytes.
        String upper = row.toUpperCase(Locale.ROOT);
        Matcher words = SCREEN_HINT_LABEL.matcher(upper);
        StringBuilder result = new StringBuilder();
        while (words.find()) {
            if (result.length() != 0) result.append(' ');
            result.append(words.group());
            String suffix = upper.substring(words.end()).trim();
            if (suffix.matches("^[12]\\b.*")) result.append(' ').append(suffix.charAt(0));
        }
        return result.toString();
    }

    static String singleLineNotice(String screen) {
        String notice = screen.trim();
        if (notice.isEmpty() || notice.length() > 32 || notice.matches("(?s).*\\R.*")) return "";
        if (notice.toUpperCase(Locale.ROOT).matches(
                ".*(?:IMSI|IMEI|MSISDN|ICCID|EID|PLMN|SUBSCRIBER|PHONE|NUMBER|CELL.?ID).*")) return "";
        return notice.replaceAll("[^\\x20-\\x7e]", " ").replaceAll("[0-9]+", "…").trim();
    }

    static String carrierFieldHints(String screen) {
        StringJoiner hints = new StringJoiner(" / ");
        int count = 0;
        for (String row : screen.split("\\R")) {
            String text = normalizeRow(row);
            Matcher field = DIAGNOSTIC_FIELD.matcher(text);
            if (!field.find()) continue;
            String value = text.substring(field.end()).trim();
            if (!value.matches("(?i)[:=]?\\s*(?:[bn]\\s*)?[0-9]{1,4}(?:\\.[0-9]{1,3})?\\s*(?:MHz|kHz)?")) {
                value = field.group().equalsIgnoreCase("NR_BAND")
                    ? "值格式未匹配（字段形状 " + bandFieldShape(value) + "）" : "值格式未匹配";
            }
            hints.add(field.group() + " " + value);
            if (++count == 5) break;
        }
        return hints.length() == 0 ? "无独立频段或带宽行" : hints.toString();
    }

    private static String bandFieldShape(String value) {
        return value.replaceAll("[0-9]{4,}", "#")
            .replaceAll("(?i)[^n0-9:=\\[\\]()., /+\\-]", "?");
    }

    static String secondaryFieldHints(String screen) {
        StringJoiner hints = new StringJoiner(" / ");
        boolean secondaryDetails = false;
        int count = 0;
        for (String row : screen.split("\\R")) {
            String text = normalizeRow(row);
            if (text.isEmpty()) continue;
            if (secondaryDetails && BANDWIDTH_ROW.matcher(text).find()) {
                int band = band(NR_BAND, text);
                int khz = bandwidth(text);
                hints.add("辅载波字段 · 频段 " + (band == 0 ? "未识别" : "n" + band)
                    + "，带宽 " + (khz == 0 ? "未识别" : khz + " kHz"));
                if (++count == 8) break;
                continue;
            }
            Matcher scc = NR_SCC_HEADER.matcher(text);
            secondaryDetails = scc.find();
            if (secondaryDetails) {
                int id = secondaryId(text, scc.end());
                hints.add("下行 SCC ID " + (id < 0 ? "未识别" : String.valueOf(id)));
                if (++count == 8) break;
                continue;
            }
            if (!CA_MARKER.matcher(text).find()) continue;
            Matcher fields = CA_LABEL.matcher(text);
            StringJoiner label = new StringJoiner(" ");
            while (fields.find()) label.add(fields.group().toUpperCase(Locale.ROOT));
            hints.add(label.toString());
            if (++count == 8) break;
        }
        return hints.length() == 0 ? "无 CA／SCC 标记" : hints.toString();
    }

    static ServiceModeSample parseScreen(CharSequence screen) {
        return parseScreen(screen, -1);
    }

    static ServiceModeSample parseScreen(CharSequence screen, int queriedSlot) {
        return parseScreen(screen, queriedSlot, null);
    }

    static ServiceModeSample parseScreen(CharSequence screen, int queriedSlot, StringBuilder failure) {
        return parseScreen(screen, queriedSlot, true, failure);
    }

    static ServiceModeSample parseObservedScreen(CharSequence screen, int activeSlot) {
        if (activeSlot < 0) return null;
        return parseScreen(screen, activeSlot, false, null);
    }

    private static ServiceModeSample parseScreen(CharSequence screen, int queriedSlot,
            boolean allowMissingSlot, StringBuilder failure) {
        int slot = -1;
        Pattern slotHeader = queriedSlot >= 0 ? QUERIED_SLOT : SLOT;
        int lteBand = 0;
        int lteKhz = 0;
        int nrBand = 0;
        int nrKhz = 0;
        int nrArfcn = -1;
        int nrPci = -1;
        boolean lteSeen = false;
        boolean servingNr = false;
        boolean saSection = false;
        boolean nrIdle = false;
        boolean unresolvedLte = false;
        boolean unresolvedNr = false;
        Integer nrSecondaryId = null;
        int nextUnnumberedScc = -1;
        boolean skipSecondaryDetails = false;
        Map<Integer, Reading> lte = new LinkedHashMap<>();
        Map<Integer, Reading> nr = new LinkedHashMap<>();
        Map<Integer, SccIdentity> identities = new LinkedHashMap<>();
        DualConnectivityTable dual = new DualConnectivityTable();

        for (String row : screen.toString().split("\\R")) {
            String text = normalizeRow(row);
            if (text.isEmpty()) continue;
            Matcher sim = slotHeader.matcher(text);
            if (queriedSlot >= 0 ? sim.find() : sim.matches()) {
                int current = Integer.parseInt(sim.group(1)) - 1;
                if (slot >= 0 && current != slot) return rejected(failure, "卡槽标题相互冲突");
                if (queriedSlot >= 0 && NON_DATA_SLOT.matcher(text).find()) {
                    return rejected(failure, "三星标记该卡槽不是数据卡");
                }
                slot = current;
                continue;
            }
            String upper = text.toUpperCase(Locale.ROOT);
            if (dual.consume(upper)) continue;
            servingNr |= SERVING_NR.matcher(text).find();
            saSection |= SA_SECTION.matcher(text).find();
            if (upper.startsWith("NR_RRC:")) {
                String rrc = upper.substring("NR_RRC:".length()).trim();
                nrIdle = rrc.equals("IDLE") || rrc.equals("INACTIVE") || rrc.equals("DISCONNECTED");
            }

            Matcher nrSecondary = NR_SECONDARY.matcher(text);
            Matcher lteSecondary = LTE_SECONDARY.matcher(text);
            Matcher scc = NR_SCC_HEADER.matcher(text);
            if (scc.find()) {
                int id = secondaryId(text, scc.end());
                nrSecondaryId = id < 0 ? nextUnnumberedScc-- : id;
                skipSecondaryDetails = id == 0;
                if (skipSecondaryDetails) unresolvedNr = true;
                else mergeNrSecondary(nr, nrSecondaryId, text);
                continue;
            }
            if (NR_UL_SCC_HEADER.matcher(text).find()) {
                nrSecondaryId = null;
                skipSecondaryDetails = true;
                continue;
            }
            if ((nrSecondaryId != null || skipSecondaryDetails) && BANDWIDTH_ROW.matcher(text).find()) {
                if (!skipSecondaryDetails) mergeNrSecondary(nr, nrSecondaryId, text);
                continue;
            }
            int sccArfcn = nrSecondaryId == null || skipSecondaryDetails ? -1 : integerField(SCC_ARFCN, text);
            if (sccArfcn >= 0) {
                identities.put(nrSecondaryId, new SccIdentity(sccArfcn, integerField(SCC_PCI, text)));
                nrSecondaryId = null;
                continue;
            }
            // An unrelated label ends the SCC's band/bandwidth continuation.
            nrSecondaryId = null;
            skipSecondaryDetails = false;
            if (nrSecondary.find()) {
                unresolvedNr |= !addSecondary(nr, nrSecondary, text, true);
            } else if (lteSecondary.find()) {
                unresolvedLte |= !addSecondary(lte, lteSecondary, text, false);
            } else if (NR_PRIMARY_BAND.matcher(text).find()) {
                int value = band(NR_BAND, text);
                if (value != 0) nrBand = value;
            } else if (NR_PRIMARY_BW.matcher(text).find()) {
                int value = bandwidth(text);
                if (value != 0) nrKhz = value;
            } else if (upper.startsWith("NR_ARFCN")) {
                nrArfcn = integerField(PRIMARY_NR_ARFCN, text);
            } else if (upper.startsWith("NR_PCI")) {
                nrPci = integerField(PRIMARY_NR_PCI, text);
            } else if (upper.startsWith("LTE RRC") || upper.startsWith("LTE BAND")
                    || upper.startsWith("LTE DL BW") || upper.startsWith("BAND:") || upper.startsWith("BAND :")) {
                if (upper.startsWith("LTE")) lteSeen = true;
                if (!lteSeen) continue;
                int band = band(LTE_BAND, text);
                if (band != 0) lteBand = band;
                int khz = lteBandwidth(lteBand, bandwidth(text));
                if (khz != 0) lteKhz = khz;
            }
        }
        // Background reads already selected and retained the active SIM's vendor menu session.
        if (slot < 0 && (queriedSlot < 0 || !allowMissingSlot)) {
            return rejected(failure, "没有可验证的卡槽标题");
        }
        if (queriedSlot >= 0 && slot >= 0 && slot != queriedSlot) {
            return rejected(failure, "回复卡槽 " + (slot + 1) + " 与查询目标不同");
        }
        boolean confirmedByTitle = slot >= 0;
        if (slot < 0) slot = queriedSlot;
        boolean sa = servingNr || (saSection && lteBand == 0);
        boolean showLte = !sa && lteBand > 0;
        List<DualCarrier> nrDc = dual.downlink(false, nrBand, nrArfcn, nrPci);
        List<DualCarrier> enDc = showLte ? dual.downlink(true, nrBand, nrArfcn, nrPci) : List.of();
        boolean showNr = nrBand > 0 && (sa || !showLte || !nrIdle);
        List<Reading> readings = new ArrayList<>();
        if (showLte) {
            readings.add(new Reading(false, true, lteBand, lteKhz));
            readings.addAll(lte.values());
        }
        if (showNr) {
            readings.add(new Reading(true, true, nrBand, nrKhz));
            if (enDc.isEmpty()) unresolvedNr |= appendNrSecondaries(readings, nr, identities);
            for (DualCarrier carrier : nrDc) readings.add(carrier.reading(false));
        }
        if (showNr || nrBand == 0) {
            for (DualCarrier carrier : enDc) readings.add(carrier.reading(!showNr && carrier.primary));
        }
        if (readings.isEmpty()) return rejected(failure, (confirmedByTitle ? "页面卡槽 " : "已选择卡槽 ")
            + (slot + 1) + "，未提取到服务载波（LTE 频段 " + lteBand + "、带宽 " + lteKhz
            + " kHz，NR 频段 " + nrBand + "、带宽 " + nrKhz + " kHz）");
        if (readings.size() > MAX_CARRIERS) return rejected(failure, "载波数超出解析上限");
        return new ServiceModeSample(slot, readings, (showLte && unresolvedLte) || (showNr && unresolvedNr),
            showNr ? nrDc.size() : 0, sa && showNr);
    }

    private static int integerField(Pattern pattern, String text) {
        Matcher value = pattern.matcher(text);
        return value.find() ? Integer.parseInt(value.group(1)) : -1;
    }

    private static final class DualConnectivityTable {
        private final Map<String, DualCarrier> nrDc = new LinkedHashMap<>();
        private final Map<String, DualCarrier> enDc = new LinkedHashMap<>();
        private Map<String, DualCarrier> current;
        private DualCarrier last;

        boolean consume(String text) {
            Matcher header = DC_TABLE_HEADER.matcher(text);
            if (header.find()) {
                current = header.group(1).equals("NR") ? nrDc : enDc;
                last = null;
                return true;
            }
            if (current == null) return false;
            Matcher row = DC_TABLE_ROW.matcher(text);
            if (row.find()) {
                String cell = row.group(1);
                int band = Integer.parseInt(row.group(2));
                int width = mhzToKhz(row.group(3));
                String direction = row.group(6);
                last = new DualCarrier(band, width, Integer.parseInt(row.group(4)),
                    Integer.parseInt(row.group(5)), cell.startsWith("P"), direction.startsWith("D"));
                DualCarrier previous = current.get(cell);
                if (last.downlink || previous == null || !previous.downlink) current.put(cell, last);
                return true;
            }
            if (last != null && text.startsWith("NR_RRC:")) {
                String state = text.substring("NR_RRC:".length()).trim();
                last.downlink &= !state.equals("IDLE") && !state.equals("INACTIVE") && !state.equals("DISCONNECTED");
                return true;
            }
            if (text.startsWith("RSRP") || text.startsWith("SINR")) return true;
            current = null;
            last = null;
            return false;
        }

        List<DualCarrier> downlink(boolean lteAnchor, int mainBand, int mainArfcn, int mainPci) {
            Map<String, DualCarrier> cells = new LinkedHashMap<>();
            for (DualCarrier cell : (lteAnchor ? enDc : nrDc).values()) {
                if (!cell.downlink || cell.band < 1 || cell.band > MAX_NR_BAND) continue;
                if (lteAnchor && cell.primary && mainBand > 0) continue;
                if (cell.band == mainBand && cell.arfcn == mainArfcn
                        && (mainPci < 0 || cell.pci == mainPci)) continue;
                cells.putIfAbsent(cell.band + ":" + cell.arfcn + ":" + cell.pci, cell);
            }
            return new ArrayList<>(cells.values());
        }
    }

    private static final class DualCarrier {
        final int band;
        final int khz;
        final int arfcn;
        final int pci;
        final boolean primary;
        boolean downlink;

        DualCarrier(int band, int khz, int arfcn, int pci, boolean primary, boolean downlink) {
            this.band = band;
            this.khz = khz;
            this.arfcn = arfcn;
            this.pci = pci;
            this.primary = primary;
            this.downlink = downlink;
        }

        Reading reading(boolean primary) {
            return new Reading(true, primary, band, khz);
        }
    }

    private static ServiceModeSample rejected(StringBuilder failure, String reason) {
        if (failure != null) failure.append(reason);
        return null;
    }

    private static String normalizeRow(String row) {
        StringBuilder clean = new StringBuilder(row.length());
        for (int index = 0; index < row.length(); index++) {
            char c = row.charAt(index);
            if (Character.isSpaceChar(c) || c == '\t') clean.append(' ');
            else if (!Character.isISOControl(c) && Character.getType(c) != Character.FORMAT) clean.append(c);
        }
        return clean.toString().trim();
    }

    private static boolean addSecondary(Map<Integer, Reading> readings, Matcher secondary, String text, boolean nr) {
        int id = Integer.parseInt(secondary.group(1) != null ? secondary.group(1) : secondary.group(2));
        int band = band(nr ? NR_BAND : LTE_BAND, text);
        if (band == 0 || id == 0) return false;
        int khz = bandwidth(text);
        readings.put(id, new Reading(nr, false, band, nr ? khz : lteBandwidth(band, khz)));
        return true;
    }

    private static void mergeNrSecondary(Map<Integer, Reading> readings, int id, String text) {
        Reading previous = readings.get(id);
        int band = band(NR_BAND, text);
        int width = bandwidth(text);
        if (previous != null) {
            if (band == 0) band = previous.band;
            if (width == 0) width = previous.khz;
        }
        readings.put(id, new Reading(true, false, band, width));
    }

    private static int secondaryId(String text, int offset) {
        Matcher value = SCC_ID.matcher(text.substring(offset));
        return value.find() ? Integer.parseInt(value.group(1)) : -1;
    }

    private record SccIdentity(int arfcn, int pci) {
        boolean matches(SccIdentity other) {
            return arfcn == other.arfcn && (pci < 0 || other.pci < 0 || pci == other.pci);
        }
    }

    private static boolean appendNrSecondaries(List<Reading> readings, Map<Integer, Reading> secondaries,
            Map<Integer, SccIdentity> identities) {
        List<Integer> included = new ArrayList<>();
        for (int id : secondaries.keySet()) {
            if (id > 0) {
                readings.add(secondaries.get(id));
                included.add(id);
            }
        }
        boolean incomplete = false;
        for (Map.Entry<Integer, Reading> entry : secondaries.entrySet()) {
            int id = entry.getKey();
            if (id > 0) continue;
            Reading candidate = entry.getValue();
            if (candidate.band == 0) {
                incomplete = true;
                continue;
            }
            SccIdentity identity = identities.get(id);
            boolean duplicate = false;
            for (int previousId : included) {
                Reading previous = secondaries.get(previousId);
                if (previous.band != candidate.band) continue;
                SccIdentity previousIdentity = identities.get(previousId);
                duplicate = identity != null && previousIdentity != null
                    ? identity.matches(previousIdentity)
                    : previous.khz == candidate.khz || previous.khz == 0 || candidate.khz == 0;
                if (duplicate) break;
            }
            if (!duplicate) {
                readings.add(candidate);
                included.add(id);
            }
        }
        return incomplete;
    }

    String carrierCounts() {
        int lte = 0;
        int nr = 0;
        for (Reading carrier : readings) {
            if (carrier.nr) nr++;
            else lte++;
        }
        return "LTE " + lte + " CC，NR " + nr + " CC";
    }

    String payload() {
        StringJoiner result = new StringJoiner(",");
        result.add(Integer.toString(slot)).add(incomplete ? "1" : "0");
        for (Reading carrier : readings) {
            result.add(Integer.toString((carrier.nr ? 2 : 0) + (carrier.primary ? 1 : 0)));
            result.add(Integer.toString(carrier.band));
            result.add(Integer.toString(carrier.khz));
        }
        return result.toString();
    }

    static ServiceModeSample fromPayload(String payload) {
        if (payload == null || payload.length() > 400) return null;
        String[] values = payload.split(",", -1);
        if (values.length < 5 || (values.length - 2) % 3 != 0 || (values.length - 2) / 3 > MAX_CARRIERS) return null;
        try {
            int slot = Integer.parseInt(values[0]);
            int incomplete = Integer.parseInt(values[1]);
            if (slot < 0 || slot > 1 || incomplete < 0 || incomplete > 1) return null;
            List<Reading> readings = new ArrayList<>();
            for (int i = 2; i < values.length; i += 3) {
                int type = Integer.parseInt(values[i]);
                int band = Integer.parseInt(values[i + 1]);
                int khz = Integer.parseInt(values[i + 2]);
                if (type < 0 || type > 3 || band < (type == 2 ? 0 : 1) || band > (type >= 2 ? MAX_NR_BAND : 261)
                        || khz < 0 || khz > 2000000) return null;
                boolean nr = type >= 2;
                readings.add(new Reading(nr, (type & 1) != 0, band, nr ? khz : lteBandwidth(band, khz)));
            }
            return new ServiceModeSample(slot, readings, incomplete == 1, 0, false);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int band(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) return 0;
        int band = Integer.parseInt(matcher.group(1));
        return band <= (pattern == NR_BAND ? MAX_NR_BAND : 261) ? band : 0;
    }

    private static int bandwidth(String text) {
        Matcher matcher = BW.matcher(text);
        if (!matcher.find()) return 0;
        return mhzToKhz(matcher.group(1));
    }

    private static int lteBandwidth(int band, int khz) {
        // ServiceMode can yield B40 BW:201 for the 20 MHz carrier. Limit this correction to B40.
        if (band == 40 && khz == 201000) return 20000;
        // TS 36.101 §5.6.1 lists LTE channel widths per carrier, before any aggregation.
        switch (khz) {
            case 1400: case 3000:
                return band == 40 ? 0 : khz;
            case 5000: case 10000: case 15000: case 20000:
                return khz;
            default:
                return 0;
        }
    }

    private static int mhzToKhz(String value) {
        int khz = new BigDecimal(value).movePointRight(3).intValueExact();
        return khz <= 2000000 ? khz : 0;
    }

    private static Pattern pattern(String text) {
        return Pattern.compile(text, Pattern.CASE_INSENSITIVE);
    }

    static final class Reading {
        final boolean nr;
        final boolean primary;
        final int band;
        final int khz;

        Reading(boolean nr, boolean primary, int band, int khz) {
            this.nr = nr;
            this.primary = primary;
            this.band = band;
            this.khz = khz;
        }
    }
}
