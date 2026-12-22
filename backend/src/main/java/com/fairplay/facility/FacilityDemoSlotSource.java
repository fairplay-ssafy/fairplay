package com.fairplay.facility;

import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.FacilityGroup;
import com.fairplay.facility.FacilitySeedConverter.SourceService;
import com.fairplay.facility.FacilitySeedConverter.SpaceGroup;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * demo 슬롯의 원천. 운영 시간은 DB에 공간·요일 단위로 없어서 원본 스냅샷을 다시 변환해 얻고, 요금은 DB의 info_json에서 읽는다
 * (검수 요금이 반영된 값).
 */
@Component
@Profile("demo")
public class FacilityDemoSlotSource {

  private static final String WEEKDAY_FEE = "평일 1시간";
  private static final String WEEKEND_FEE = "주말·공휴일 1시간";
  private static final Pattern TIME = Pattern.compile("(?:[01]\\d|2[0-3]):[0-5]\\d|24:00");

  private final ObjectMapper mapper;
  private final FacilitySeedConverter converter;
  private final JdbcTemplate jdbc;

  public FacilityDemoSlotSource(
      ObjectMapper mapper, FacilitySeedConverter converter, JdbcTemplate jdbc) {
    this.mapper = mapper;
    this.converter = converter;
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public List<SpaceSchedule> read(Path snapshot) {
    var conversion = converter.convert(readJson(snapshot));
    List<SpaceSchedule> schedules = new ArrayList<>();
    for (FacilityGroup facility : conversion.facilities()) {
      for (SpaceGroup space : facility.spaces()) {
        jdbc.query(
            """
            SELECT s.id, f.info_json
            FROM space s JOIN facility f ON f.id = s.facility_id
            WHERE f.source_key = ? AND s.name = ? AND s.sport = ?
              AND f.status = 'ACTIVE' AND s.status = 'ACTIVE'
            """,
            row -> {
              JsonNode info = parse(row.getString("info_json"));
              schedules.add(
                  new SpaceSchedule(
                      row.getLong("id"),
                      windows(space.sources(), Day.WEEKDAY),
                      windows(space.sources(), Day.WEEKEND),
                      hourlyFee(info, WEEKDAY_FEE),
                      hourlyFee(info, WEEKEND_FEE)));
            },
            facility.location().key(),
            space.name(),
            space.sport());
      }
    }
    return List.copyOf(schedules);
  }

  /** 맞닿거나 겹치는 운영 구간은 하나로 합친다. 시각이 없거나 시작이 종료보다 늦은 원본 행은 뺀다. */
  static List<Window> windows(List<SourceService> sources, Day day) {
    List<Window> sorted =
        sources.stream()
            .filter(source -> source.day() == day)
            .filter(source -> valid(source.raw(), "v_min") && valid(source.raw(), "v_max"))
            .map(
                source ->
                    new Window(minutes(source.raw(), "v_min"), minutes(source.raw(), "v_max")))
            .filter(window -> window.open() < window.close())
            .sorted(Comparator.comparingInt(Window::open))
            .toList();
    List<Window> merged = new ArrayList<>();
    for (Window window : sorted) {
      if (!merged.isEmpty() && window.open() <= merged.getLast().close()) {
        Window last = merged.removeLast();
        merged.add(new Window(last.open(), Math.max(last.close(), window.close())));
      } else {
        merged.add(window);
      }
    }
    return List.copyOf(merged);
  }

  private static boolean valid(JsonNode row, String key) {
    return TIME.matcher(row.path(key).asText("").strip()).matches();
  }

  private static int minutes(JsonNode row, String key) {
    String[] parts = row.path(key).asText().strip().split(":");
    return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
  }

  private static Integer hourlyFee(JsonNode info, String label) {
    for (JsonNode fee : info.path("fees")) {
      if (label.equals(fee.path("label").asText()) && fee.path("amount").canConvertToInt()) {
        return fee.path("amount").intValue();
      }
    }
    return null;
  }

  private JsonNode readJson(Path path) {
    try {
      return mapper.readTree(Files.readAllBytes(path));
    } catch (IOException exception) {
      throw new UncheckedIOException("시설 원본 JSON을 읽지 못했습니다.", exception);
    }
  }

  private JsonNode parse(String json) {
    try {
      return json == null ? mapper.createObjectNode() : mapper.readTree(json);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("info_json을 읽지 못했습니다.", exception);
    }
  }

  /** 자정부터의 분. 24:00은 1440. */
  public record Window(int open, int close) {}

  /** hourlyFee가 null이면 그 요일의 요금을 모르는 것이다. */
  public record SpaceSchedule(
      long spaceId,
      List<Window> weekday,
      List<Window> weekend,
      Integer weekdayHourlyFee,
      Integer weekendHourlyFee) {}
}
