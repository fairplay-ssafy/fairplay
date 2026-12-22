package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.facility.FacilityDemoSlotSource.Window;
import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.SourceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FacilityDemoSlotSourceTest {

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("겹치거나 맞닿은 구간은 합치고, 다른 요일·요일 미상·시각 없는 행은 뺀다")
  void mergesWindowsOfOneDay() {
    var sources =
        java.util.List.of(
            source(Day.WEEKDAY, "18:00", "24:00"),
            source(Day.WEEKDAY, "06:00", "09:00"),
            source(Day.WEEKDAY, "09:00", "12:00"),
            source(Day.WEEKDAY, "11:00", "13:00"),
            source(Day.WEEKDAY, "00:00", "00:00"),
            source(Day.WEEKDAY, "", ""),
            source(Day.WEEKEND, "13:00", "18:00"),
            source(Day.UNKNOWN, "13:00", "18:00"));

    assertThat(FacilityDemoSlotSource.windows(sources, Day.WEEKDAY))
        .containsExactly(new Window(360, 780), new Window(1080, 1440));
  }

  private SourceService source(Day day, String open, String close) {
    return new SourceService(
        "id", day, mapper.createObjectNode().put("v_min", open).put("v_max", close));
  }
}
