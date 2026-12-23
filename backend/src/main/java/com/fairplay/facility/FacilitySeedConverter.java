package com.fairplay.facility;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
public class FacilitySeedConverter {

  private static final Pattern WEEKDAY = Pattern.compile("평일|월\\s*[-~∼]\\s*금");
  private static final Pattern WEEKEND = Pattern.compile("주말|(?:공)?휴일|토요일|일요일|토\\s*[/,·~–-]\\s*일");
  private static final Pattern SCHEDULE_WORDS =
      Pattern.compile("주간(?:사용)?|야간(?:사용)?|새벽(?:할증)?|아침|오전|오후|저녁|낮|조기(?:사용)?");
  private static final Pattern SCHEDULE_CONNECTOR = Pattern.compile("\\s+및\\s+");
  private static final Pattern SCHEDULE_EXPRESSION = Pattern.compile("[\\s\\d:시분~/,.·–∼-]+");
  private static final Pattern SCHEDULE_SEPARATORS = Pattern.compile("[\\s~/,.·–∼-]*");
  private static final Pattern KOREAN_DATE_RANGE =
      Pattern.compile("\\d{1,2}월\\s*\\d{1,2}일\\s*[-~–∼]\\s*(?:\\d{1,2}월\\s*)?\\d{1,2}일");
  private static final Pattern SCHEDULE_BRACKETS = Pattern.compile("[\\[(]([^()\\[\\]]*)[\\])]");
  private static final Pattern IDENTIFIED_COURT =
      Pattern.compile("(?:[A-Z]|\\d+)\\s*코트|\\d+\\s*번(?:\\s*코트)?|(?:테니스장|코트)\\s*\\d+|\\d+\\s*면");
  private static final Pattern COURT_SUFFIX =
      Pattern.compile("(" + IDENTIFIED_COURT.pattern() + ")(?:\\s*[-–—]\\s*|\\s+)(.+)$");
  private static final Pattern COURT_AFTER_SCHEDULE =
      Pattern.compile("^(.*?)\\s+/\\s+(.+)\\s+/\\s+(" + IDENTIFIED_COURT.pattern() + ")\\s*$");
  private static final Pattern SCHEDULE_BEFORE_COURT =
      Pattern.compile("(?:\\s+(?:평일|주말|공휴일|주간|야간|새벽|아침|오전|오후|저녁|낮|조기))+\\s*$");
  private static final Pattern YEAR_PREFIX =
      Pattern.compile("^\\s*(?:\\d{4}년(?:도)?[\\s_]*|\\d{2}년[\\s_]+)");
  private static final Pattern DATE_RANGE_PREFIX =
      Pattern.compile("^\\s*\\d{1,2}/\\d{1,2}\\s*[-~–∼]\\s*\\d{1,2}/\\d{1,2}\\s*");
  private static final Pattern TIME = Pattern.compile("(?:[01]\\d|2[0-3]):[0-5]\\d");
  private static final Pattern TAG = Pattern.compile("<[^>]*>");

  public Conversion convert(JsonNode snapshot) {
    JsonNode data = snapshot.path("DATA");
    if (!data.isArray()) {
      throw new IllegalArgumentException("시설 원본 JSON에 DATA 배열이 필요합니다.");
    }

    List<Issue> held = new ArrayList<>();
    List<Issue> failed = new ArrayList<>();
    Map<String, Integer> idCounts = new HashMap<>();
    for (JsonNode row : data) {
      if (active(row)) {
        idCounts.merge(value(row, "svcid"), 1, Integer::sum);
      }
    }

    int excluded = 0;
    Map<String, List<Candidate>> byFacility = new TreeMap<>();
    for (JsonNode row : data) {
      if (!active(row)) {
        excluded++;
        continue;
      }
      String id = value(row, "svcid");
      if (!fits(id, 30) || idCounts.get(id) > 1) {
        failed.add(new Issue(id, "missing_invalid_or_duplicate_service_id", null, null, null, row));
        continue;
      }
      Candidate candidate = candidate(row, id, failed, held);
      if (candidate != null) {
        byFacility
            .computeIfAbsent(candidate.location().key(), ignored -> new ArrayList<>())
            .add(candidate);
      }
    }

    List<FacilityGroup> facilities = new ArrayList<>();
    for (List<Candidate> candidates : byFacility.values()) {
      candidates.sort(Comparator.comparing(Candidate::id));
      FacilityGroup facility = groupFacility(candidates, held);
      if (facility != null) {
        facilities.add(facility);
      }
    }
    return new Conversion(
        data.size(), excluded, List.copyOf(facilities), List.copyOf(held), List.copyOf(failed));
  }

  private static Candidate candidate(
      JsonNode row, String id, List<Issue> failed, List<Issue> held) {
    String place = value(row, "placenm");
    String area = value(row, "areanm");
    String sport = value(row, "minclassnm");
    String title = value(row, "svcnm");
    BigDecimal latitude = coordinate(value(row, "y"), 90);
    BigDecimal longitude = coordinate(value(row, "x"), 180);
    if (!fits(place, 100) || !fits(area, 20) || !fits(sport, 30) || title.isEmpty()) {
      failed.add(new Issue(id, "invalid_required_facility_or_space_field", null, null, null, row));
      return null;
    }
    if (latitude == null || longitude == null) {
      held.add(new Issue(id, "unverified_coordinates", null, null, null, row));
      return null;
    }
    String spaceName = spaceName(place, title);
    String payType =
        switch (value(row, "payatnm")) {
          case "유료", "유료(요금안내문의)" -> "PAID";
          case "무료" -> "FREE";
          default -> "";
        };
    String key = "%s|%s|%s".formatted(place, round(latitude, 4), round(longitude, 4));
    return new Candidate(
        id,
        new Location(
            key, FacilityNames.display(place), area, round(latitude, 7), round(longitude, 7)),
        sport,
        spaceName,
        weekday(title),
        payType,
        row);
  }

  private static FacilityGroup groupFacility(List<Candidate> candidates, List<Issue> held) {
    Candidate first = candidates.getFirst();
    if (candidates.stream()
        .anyMatch(candidate -> !candidate.location().area().equals(first.location().area()))) {
      hold(candidates, "conflicting_facility_area", held);
      return null;
    }
    if (first.payType().isEmpty()
        || candidates.stream()
            .anyMatch(candidate -> !candidate.payType().equals(first.payType()))) {
      hold(candidates, "mixed_or_unverified_facility_pay_type", held);
      return null;
    }

    Map<String, List<Candidate>> bySpace = new TreeMap<>();
    for (Candidate candidate : candidates) {
      if (!fits(candidate.spaceName(), 50)) {
        hold(List.of(candidate), "unverified_space_name", held);
      } else {
        String key = candidate.sport() + "|" + candidate.spaceName();
        bySpace.computeIfAbsent(key, ignored -> new ArrayList<>()).add(candidate);
      }
    }
    List<SpaceGroup> spaces = new ArrayList<>();
    for (List<Candidate> space : bySpace.values()) {
      String weekday = representative(space, Day.WEEKDAY);
      String weekend = representative(space, Day.WEEKEND);
      if (weekday == null && weekend == null) {
        hold(space, "unverified_service_day", held);
        continue;
      }
      List<SourceService> sources = new ArrayList<>();
      for (Candidate row : space) {
        sources.add(new SourceService(row.id(), row.day(), row.raw()));
        if (row.day() == Day.UNKNOWN) {
          hold(List.of(row), "unverified_service_day", held);
        }
      }
      Candidate sample = space.getFirst();
      spaces.add(
          new SpaceGroup(
              sample.spaceName(), sample.sport(), weekday, weekend, List.copyOf(sources)));
    }
    if (spaces.isEmpty()) {
      return null;
    }
    return new FacilityGroup(
        first.location(),
        first.payType(),
        optional(candidates, "telno", 30),
        optional(candidates, "usetgtinfo", 100),
        operatingTime(candidates, "v_min", false),
        operatingTime(candidates, "v_max", true),
        notice(candidates),
        optional(candidates, "svcurl", 500),
        List.copyOf(spaces));
  }

  private static String spaceName(String place, String title) {
    // Keep court numbers and indoor/outdoor labels when stripping schedule qualifiers.
    boolean identifiedCourt = IDENTIFIED_COURT.matcher(title).find();
    String name =
        SCHEDULE_BRACKETS
            .matcher(title)
            .replaceAll(
                match -> {
                  String raw = match.group(1);
                  if (identifiedCourt && raw.strip().matches("(?:조명|라이트)(?:\\s*사용)?")) {
                    return " ";
                  }
                  return isScheduleQualifier(raw)
                      ? " "
                      : java.util.regex.Matcher.quoteReplacement(match.group());
                });
    name = YEAR_PREFIX.matcher(name).replaceFirst("");
    name = name.replaceFirst("^\\s*\\d{1,2}월[\\s_]*", "");
    name = name.replaceFirst("\\s*-\\s*\\d{4}년.*$", "");
    name = name.replaceFirst("\\s*-\\s*" + Pattern.quote(place) + "\\s*$", "");
    name = name.replaceFirst("\\s*-\\s*(?:평일|주말|공휴일|토/일/공휴일)\\s*$", "");
    name = name.replaceFirst("\\s*(?:주간|야간|오전|오후)\\s*접수\\s*$", "");
    if (identifiedCourt) {
      name = DATE_RANGE_PREFIX.matcher(name).replaceFirst("");
      var courtAfterSchedule = COURT_AFTER_SCHEDULE.matcher(name);
      if (courtAfterSchedule.matches() && isScheduleQualifier(courtAfterSchedule.group(2))) {
        name = courtAfterSchedule.group(1) + " " + courtAfterSchedule.group(3);
      }
      var suffix = COURT_SUFFIX.matcher(name);
      if (suffix.find() && isScheduleQualifier(suffix.group(2))) {
        name = name.substring(0, suffix.end(1));
      }
      var court = IDENTIFIED_COURT.matcher(name);
      if (court.find()) {
        String prefix = name.substring(0, court.start());
        name =
            SCHEDULE_BEFORE_COURT.matcher(prefix).replaceFirst(" ") + name.substring(court.start());
      }
      name =
          name.replaceAll("(?<!\\S)(?:\\d{4}년|\\d{1,2}월|평일|주말(?:·공휴일)?|공휴일|토/일/공휴일)(?!\\S)", " ");
    }
    return name.replaceAll("\\s+", " ").strip();
  }

  private static boolean isScheduleQualifier(String text) {
    String rest = WEEKDAY.matcher(text).replaceAll(" ");
    rest = WEEKEND.matcher(rest).replaceAll(" ");
    rest = SCHEDULE_WORDS.matcher(rest).replaceAll(" ");
    rest = KOREAN_DATE_RANGE.matcher(rest).replaceAll(" ");
    boolean scheduleWord = !rest.equals(text);
    rest = SCHEDULE_CONNECTOR.matcher(rest).replaceAll(" ");
    boolean clock = text.contains(":") || text.matches(".*\\d\\s*시.*");
    return (scheduleWord && SCHEDULE_SEPARATORS.matcher(rest).matches())
        || (clock && SCHEDULE_EXPRESSION.matcher(rest).matches());
  }

  private static Day weekday(String title) {
    boolean weekday = WEEKDAY.matcher(title).find();
    boolean weekend = WEEKEND.matcher(title).find();
    if (weekday == weekend) {
      return Day.UNKNOWN;
    }
    return weekday ? Day.WEEKDAY : Day.WEEKEND;
  }

  private static String representative(List<Candidate> rows, Day day) {
    return rows.stream()
        .filter(row -> row.day() == day)
        .map(Candidate::id)
        .findFirst()
        .orElse(null);
  }

  private static void hold(List<Candidate> rows, String reason, List<Issue> issues) {
    for (Candidate row : rows) {
      issues.add(
          new Issue(
              row.id(), reason, row.location().key(), row.spaceName(), row.sport(), row.raw()));
    }
  }

  private static String optional(List<Candidate> candidates, String key, int length) {
    return candidates.stream()
        .map(row -> value(row.raw(), key))
        .filter(text -> fits(text, length))
        .findFirst()
        .orElse(null);
  }

  private static String operatingTime(List<Candidate> candidates, String key, boolean closing) {
    Comparator<String> order = closing ? Comparator.reverseOrder() : Comparator.naturalOrder();
    return candidates.stream()
        .map(row -> value(row.raw(), key))
        .filter(time -> TIME.matcher(time).matches() || (closing && time.equals("24:00")))
        .min(order)
        .orElse(null);
  }

  private static String notice(List<Candidate> candidates) {
    return candidates.stream()
        .map(row -> value(row.raw(), "dtlcont"))
        .map(html -> HtmlUtils.htmlUnescape(TAG.matcher(html).replaceAll(" ")).strip())
        .filter(text -> !text.isEmpty())
        .findFirst()
        .orElse(null);
  }

  private static boolean active(JsonNode row) {
    return value(row, "svcstatnm").equals("접수중");
  }

  private static BigDecimal coordinate(String text, int maximum) {
    try {
      BigDecimal value = new BigDecimal(text);
      return value.abs().compareTo(BigDecimal.valueOf(maximum)) <= 0 ? value : null;
    } catch (NumberFormatException exception) {
      return null;
    }
  }

  private static BigDecimal round(BigDecimal value, int scale) {
    return value.setScale(scale, RoundingMode.HALF_UP);
  }

  private static String value(JsonNode row, String key) {
    return row.path(key).asText("").strip();
  }

  private static boolean fits(String value, int length) {
    return !value.isEmpty() && value.codePointCount(0, value.length()) <= length;
  }

  private record Candidate(
      String id,
      Location location,
      String sport,
      String spaceName,
      Day day,
      String payType,
      JsonNode raw) {}

  public enum Day {
    WEEKDAY,
    WEEKEND,
    UNKNOWN
  }

  public record Location(
      String key, String name, String area, BigDecimal latitude, BigDecimal longitude) {}

  public record SourceService(String id, Day day, JsonNode raw) {}

  public record SpaceGroup(
      String name, String sport, String weekdayId, String weekendId, List<SourceService> sources) {}

  public record FacilityGroup(
      Location location,
      String payType,
      String phone,
      String targetInfo,
      String openTime,
      String closeTime,
      String notice,
      String sourceUrl,
      List<SpaceGroup> spaces) {}

  public record Issue(
      String serviceId,
      String reason,
      String facilityKey,
      String spaceName,
      String sport,
      JsonNode raw) {}

  public record Conversion(
      int total,
      int excluded,
      List<FacilityGroup> facilities,
      List<Issue> held,
      List<Issue> failed) {}
}
