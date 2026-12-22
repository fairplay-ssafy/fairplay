package com.fairplay.facility;

import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.FacilityGroup;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
class FacilityNoticeParser {

  private static final Pattern AMOUNT =
      Pattern.compile("(?<![\\d,])([0-9]+(?:,[0-9]{3})*)\\s*(천|만)?\\s*원");
  private static final Pattern UNIT =
      Pattern.compile("(?<![\\d.])([12])\\s*시간(?!\\s*(?:\\d+\\s*분|반))");
  private static final Pattern TABLE_UNIT = Pattern.compile("(?:1코트\\s*)?[12]\\s*시간");
  private static final Pattern EXTRA = Pattern.compile("초과|추가");
  private static final Pattern EXPLICIT_EXTRA =
      Pattern.compile(
          "(?:\\d+\\s*시간\\s*)?초과\\s*(?:시\\s*)?(?:추가\\s*)?1\\s*시간(?:당)?\\s*[:：]?\\s*(.+)");
  private static final Pattern EXCLUDED_FEE =
      Pattern.compile("조명|라이트|할증|수수료|감면|할인|보증금|환불|위약금|야간|월정기|강습|레슨");
  private static final Pattern WEEKEND = Pattern.compile("주말|공휴일|휴일|토요일|일요일|토\\s*[/·,~–-]\\s*일");
  private static final Pattern SEASON = Pattern.compile("하절기|동절기");
  private static final String CLOCK =
      "((?:[01]?\\d|2[0-4]))(?:\\s*:\\s*([0-5]\\d)|\\s*시(?:\\s*([0-5]?\\d)\\s*분)?)";
  private static final Pattern HOURS = Pattern.compile(CLOCK + "\\s*(?:[~～∼–-]|부터)\\s*" + CLOCK);
  private static final Pattern OPERATING_HOURS =
      Pattern.compile("운영\\s*시간\\s*(?:은|[:：])?\\s*" + HOURS.pattern());
  private static final Pattern HOURS_HEADING =
      Pattern.compile("^(?:[•○*·o-]\\s*)?(?:체육시설\\s*)?(?:운영|이용)\\s*시간\\s*[:：]");
  private static final Pattern EVERY_DAY = Pattern.compile("매일|연중무휴|월\\s*[-~∼–]\\s*일");
  private static final Pattern FACILITY_STATUS =
      Pattern.compile("^(?:[•○*·-]\\s*)?(?:시설\\s*(?:현황|규모)|코트\\s*(?:현황|구성))\\s*[:：]\\s*(.+)$");
  private static final Pattern FEE_NOTE =
      Pattern.compile("^(?:[•○*·-]\\s*)?(?:감면\\s*(?:대상|안내)|요금\\s*(?:비고|참고))\\s*[:：]\\s*(.+)$");
  private static final Pattern RESERVATION_OPEN =
      Pattern.compile(
          "^(?:[•○*·-]\\s*)?(?:예약\\s*(?:오픈|개시|접수\\s*시작)|접수\\s*(?:오픈|개시|시작))\\s*[:：]\\s*(.+)$");
  private static final Pattern OPEN_ANNOUNCEMENT =
      Pattern.compile("^(?:[•○*·-]\\s*)?(매월[^.!?]{1,100}(?:오픈|접수\\s*시작)[^.!?]{0,80})[.!]?$");
  private static final Pattern TABLE_CELL =
      Pattern.compile("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>");
  private static final Pattern TABLE = Pattern.compile("(?is)<table\\b[^>]*>(.*?)</table\\s*>");
  private static final Pattern TABLE_ROW = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>");
  private static final Pattern TABLE_SPAN =
      Pattern.compile("(?is)<t[dh]\\b[^>]*\\s(?:colspan|rowspan)\\s*=");
  private static final Pattern TAG = Pattern.compile("<[^>]*>");
  private static final String TABLE_BOUNDARY = "\ue001";
  private static final String CELL_BOUNDARY = "\ue000";

  Map<String, Object> parse(FacilityGroup facility) {
    var notices =
        facility.spaces().stream()
            .flatMap(space -> space.sources().stream())
            .map(source -> new Notice(source.raw().path("dtlcont").asText(""), source.day()))
            .filter(notice -> !notice.text().isBlank())
            .distinct()
            .toList();
    return parseNotices(notices, "FREE".equals(facility.payType()));
  }

  Map<String, Object> parse(List<String> notices, boolean free) {
    return parseNotices(notices.stream().map(text -> new Notice(text, Day.UNKNOWN)).toList(), free);
  }

  private Map<String, Object> parseNotices(List<Notice> notices, boolean free) {
    var fees = new LinkedHashMap<String, Set<Integer>>();
    var hours = new LinkedHashMap<DaySeason, Set<Hours>>();
    var notes = new LinkedHashMap<String, Set<String>>();
    for (Notice notice : notices) {
      readIndentedFees(notice.text(), fees);
      List<String> tableHeader = List.of();
      for (String line : noticeLines(notice.text())) {
        if (TABLE_BOUNDARY.equals(line)) {
          tableHeader = List.of();
          continue;
        }
        if (line.contains(CELL_BOUNDARY)) {
          var cells = Arrays.stream(line.split(CELL_BOUNDARY, -1)).map(String::strip).toList();
          if (cells.stream().filter(cell -> dayType(cell) != null).count() >= 2
              && !AMOUNT.matcher(line).find()) {
            tableHeader = cells;
          } else if (!tableHeader.isEmpty() && AMOUNT.matcher(line).find()) {
            readTableFees(tableHeader, cells, fees);
            tableHeader = List.of();
          }
        } else {
          tableHeader = List.of();
          readFee(line, fees);
        }
        line = line.replace(CELL_BOUNDARY, " ");
        readHours(line, hours);
        readSeasonalOperatingHours(line, notice.day(), hours);
        addText(notes, "feeNote", FEE_NOTE, line);
        addText(notes, "facilityStatus", FACILITY_STATUS, line);
        addText(notes, "reservationOpen", RESERVATION_OPEN, line);
        addText(notes, "reservationOpen", OPEN_ANNOUNCEMENT, line);
      }
    }
    if (free) {
      fees.clear();
      put(fees, "평일 1시간", 0);
      put(fees, "주말·공휴일 1시간", 0);
    }

    Map<String, Object> info = new LinkedHashMap<>();
    var hoursRows =
        hours.entrySet().stream()
            .filter(row -> row.getValue().size() == 1)
            .map(
                row -> {
                  Hours period = row.getValue().iterator().next();
                  return Map.of(
                      "season",
                      row.getKey().season(),
                      "dayType",
                      row.getKey().day(),
                      "open",
                      period.open(),
                      "close",
                      period.close());
                })
            .toList();
    if (!hoursRows.isEmpty()) {
      info.put("hours", hoursRows);
    }
    var feeRows =
        fees.entrySet().stream()
            .filter(row -> row.getValue().size() == 1)
            .map(row -> Map.of("label", row.getKey(), "amount", row.getValue().iterator().next()))
            .toList();
    if (!feeRows.isEmpty()) {
      info.put("fees", feeRows);
    }
    notes.forEach(
        (key, values) -> {
          if (values.size() == 1) {
            info.put(key, values.iterator().next());
          }
        });
    return info;
  }

  private static List<String> noticeLines(String html) {
    String content = html.replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1>", "");
    String text =
        TABLE
            .matcher(content)
            .replaceAll(
                table -> java.util.regex.Matcher.quoteReplacement(tableLines(table.group(1))))
            .replaceAll("(?i)</?(?:p|div|br|li|tr|h[1-6])\\b[^>]*>", "\n");
    text = TAG.matcher(text).replaceAll(" ");
    return HtmlUtils.htmlUnescape(text)
        .replace('\u00a0', ' ')
        .lines()
        .map(line -> line.replaceAll("[ \\u200b]+", " ").strip())
        .filter(line -> !line.isEmpty())
        .toList();
  }

  private static String tableLines(String table) {
    String boundary = "\n" + TABLE_BOUNDARY + "\n";
    if (TABLE_SPAN.matcher(table).find()) {
      return boundary;
    }
    var rows =
        TABLE_ROW
            .matcher(table)
            .results()
            .map(
                row ->
                    TABLE_CELL
                        .matcher(row.group(1))
                        .results()
                        .map(
                            cell ->
                                TAG.matcher(cell.group(1)).replaceAll(" ").replaceAll("\\s+", " "))
                        .collect(java.util.stream.Collectors.joining(CELL_BOUNDARY)))
            .toList();
    return boundary + String.join("\n", rows) + boundary;
  }

  private static void readTableFees(
      List<String> header, List<String> cells, Map<String, Set<Integer>> fees) {
    if (header.size() != cells.size()) {
      return;
    }
    var periods = new LinkedHashSet<String>();
    for (int index = 0; index < header.size(); index++) {
      if (header.get(index).replaceAll("\\s+", "").matches("기준|단위|이용단위|이용시간|대관시간|비고")
          && TABLE_UNIT.matcher(cells.get(index)).matches()) {
        periods.add(cells.get(index));
      }
    }
    if (periods.size() > 1) {
      return;
    }
    for (int index = 0; index < header.size(); index++) {
      String heading = header.get(index);
      String amount = cells.get(index);
      if (dayType(heading) == null || !AMOUNT.matcher(amount).matches()) {
        continue;
      }
      var explicitUnit = UNIT.matcher(heading);
      String period = periods.isEmpty() ? "" : periods.iterator().next();
      if (explicitUnit.find()) {
        var commonUnit = UNIT.matcher(period);
        if (!commonUnit.find() || commonUnit.group(1).equals(explicitUnit.group(1))) {
          readFee(heading + " " + amount, fees);
        }
      } else if (!period.isEmpty()) {
        readFee(heading + " " + amount + " " + period, fees);
      }
    }
  }

  private static void readIndentedFees(String text, Map<String, Set<Integer>> fees) {
    // The OA-2266 export also represents table cells as consecutive indented lines.
    String[] blocks = text.replace("\r\n", "\n").replace('\r', '\n').split("\\n[ \\t]*\\n");
    for (int index = 0; index + 1 < blocks.length; index++) {
      List<String> header = indentedCells(blocks[index]);
      List<String> cells = indentedCells(blocks[index + 1]);
      var normalized = header.stream().map(cell -> cell.replaceAll("\\s+", "")).toList();
      // The 신도림 export splits its time and remarks cells into two lines each.
      if (normalized.equals(List.of("구분", "요일", "시간", "평일주간", "주말/야간", "비고"))
          && cells.size() == 8
          && cells.get(2).matches(".*\\d:\\d{2}.*주간")
          && cells.get(3).matches(".*\\d:\\d{2}.*야간")
          && AMOUNT.matcher(cells.get(4)).matches()
          && AMOUNT.matcher(cells.get(5)).matches()
          && cells.get(6).equals("1코트")
          && TABLE_UNIT.matcher(cells.get(7)).matches()) {
        readFee(header.get(3) + " " + cells.get(4) + " " + cells.get(7), fees);
      }
    }
  }

  private static List<String> indentedCells(String block) {
    return block
        .lines()
        .filter(line -> line.startsWith("\t\t"))
        .map(String::strip)
        .dropWhile(String::isEmpty)
        .toList();
  }

  private static void readFee(String line, Map<String, Set<Integer>> fees) {
    String day = dayType(line);
    if (EXCLUDED_FEE.matcher(line).find()) {
      return;
    }
    var additional = EXPLICIT_EXTRA.matcher(line);
    if (additional.find()) {
      String label = day == null ? "초과 1시간" : day + " 초과 1시간";
      var amount = AMOUNT.matcher(additional.group(1));
      if (amount.lookingAt()) {
        recordRate("1시간 " + amount.group(), label, fees);
      }
      line = line.substring(0, additional.start());
    }
    if (day != null && !EXTRA.matcher(line).find()) {
      for (String rate : line.split("(?<=원)\\s*[,/]\\s*(?=[12]\\s*시간)")) {
        recordRate(rate, day + " 1시간", fees);
      }
    }
  }

  private static void recordRate(String line, String label, Map<String, Set<Integer>> fees) {
    var amount = AMOUNT.matcher(line);
    var unit = UNIT.matcher(line);
    if (!amount.find() || !unit.find()) {
      return;
    }
    String number = amount.group(1).replace(",", "");
    String suffix = amount.group(2);
    int hours = Integer.parseInt(unit.group(1));
    if (amount.find() || unit.find()) {
      return;
    }
    try {
      int factor = "만".equals(suffix) ? 10_000 : "천".equals(suffix) ? 1_000 : 1;
      int won = Math.multiplyExact(Integer.parseInt(number), factor);
      if (won % hours == 0) {
        put(fees, label, won / hours);
      }
    } catch (ArithmeticException | NumberFormatException ignored) {
      // Amounts outside the integer JSON contract are omitted.
    }
  }

  private static void readHours(String line, Map<DaySeason, Set<Hours>> hours) {
    String day = dayType(line);
    var time = HOURS.matcher(line);
    if (day == null
        || EXCLUDED_FEE.matcher(line).find()
        || line.matches(".*(?:예약|접수|신청|결제).*")
        || !time.find()) {
      return;
    }
    var season = SEASON.matcher(line);
    String seasonName = season.find() ? season.group() : null;
    if (seasonName == null || season.find()) {
      return;
    }
    String open = clock(time.group(1), time.group(2), time.group(3));
    String close = clock(time.group(4), time.group(5), time.group(6));
    if (!time.find() && open.compareTo(close) < 0 && close.compareTo("24:00") <= 0) {
      put(hours, new DaySeason(day, seasonName), new Hours(open, close));
    }
  }

  private static String clock(String h, String colonMinutes, String wordMinutes) {
    String minutes = colonMinutes == null ? wordMinutes : colonMinutes;
    return "%02d:%02d"
        .formatted(Integer.parseInt(h), minutes == null ? 0 : Integer.parseInt(minutes));
  }

  private static void readSeasonalOperatingHours(
      String line, Day sourceDay, Map<DaySeason, Set<Hours>> hours) {
    boolean explicitHeading = HOURS_HEADING.matcher(line).find();
    var seasons = SEASON.matcher(line).results().toList();
    for (int index = 0; index < seasons.size(); index++) {
      var season = seasons.get(index);
      int end = index + 1 == seasons.size() ? line.length() : seasons.get(index + 1).start();
      String segment = line.substring(season.end(), end);
      var windows = (explicitHeading ? HOURS : OPERATING_HOURS).matcher(segment).results().toList();
      if (windows.isEmpty()) {
        continue;
      }
      String open =
          clock(
              windows.getFirst().group(1),
              windows.getFirst().group(2),
              windows.getFirst().group(3));
      String close = open;
      boolean continuous = true;
      for (var window : windows) {
        String start = clock(window.group(1), window.group(2), window.group(3));
        String finish = clock(window.group(4), window.group(5), window.group(6));
        if (!start.equals(close) || start.compareTo(finish) >= 0 || finish.compareTo("24:00") > 0) {
          continuous = false;
          break;
        }
        close = finish;
      }
      if (continuous) {
        var period = new Hours(open, close);
        for (String day : operatingDays(segment, line, sourceDay)) {
          put(hours, new DaySeason(day, season.group()), period);
        }
      }
    }
  }

  private static List<String> operatingDays(String segment, String line, Day sourceDay) {
    String inlineDay = dayType(segment);
    if (inlineDay != null) {
      return List.of(inlineDay);
    }
    if (EVERY_DAY.matcher(segment).find() || EVERY_DAY.matcher(line).find()) {
      return List.of("평일", "주말·공휴일");
    }
    if (line.contains("평일") && WEEKEND.matcher(line).find()) {
      return List.of();
    }
    String lineDay = dayType(line);
    if (lineDay != null) {
      return List.of(lineDay);
    }
    return switch (sourceDay) {
      case WEEKDAY -> List.of("평일");
      case WEEKEND -> List.of("주말·공휴일");
      case UNKNOWN -> List.of();
    };
  }

  private static String dayType(String text) {
    boolean weekday = text.contains("평일");
    boolean weekend = WEEKEND.matcher(text).find();
    return weekday == weekend ? null : weekday ? "평일" : "주말·공휴일";
  }

  private static void addText(
      Map<String, Set<String>> notes, String key, Pattern pattern, String line) {
    var matcher = pattern.matcher(line);
    if (matcher.matches()) {
      put(notes, key, matcher.group(1).strip());
    }
  }

  private static <K, V> void put(Map<K, Set<V>> values, K key, V value) {
    values.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(value);
  }

  private record DaySeason(String day, String season) {}

  private record Hours(String open, String close) {}

  private record Notice(String text, Day day) {}
}
