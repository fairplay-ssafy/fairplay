package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.facility.FacilitySeedConverter.FacilityGroup;
import com.fairplay.facility.FacilitySeedConverter.Location;
import com.fairplay.facility.FacilitySeedConverter.SpaceGroup;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class FacilitySeedStoreIntegrationTest {

  @Autowired FacilitySeedStore store;
  @Autowired JdbcTemplate jdbc;
  @Autowired FacilitySeedConverter converter;
  @Autowired ObjectMapper mapper;
  @Autowired FacilityNoticeParser noticeParser;

  @Test
  @DisplayName("같은 시설의 두 코트를 재적재하면 시설과 코트 ID 및 시설 부가 정보를 유지한다")
  void persistsTogetherAndReplaysWithStableIds() {
    String key = "안골공원|37.0200|127.0300";
    var location =
        new Location(key, "안골공원", "구로구", new BigDecimal("37.02001"), new BigDecimal("127.03001"));
    var facility =
        new FacilityGroup(
            location,
            "FREE",
            null,
            null,
            "09:00",
            "24:00",
            "안내",
            null,
            List.of(
                new SpaceGroup("A코트", "테니스장", "ISSUE20A", null, List.of()),
                new SpaceGroup("B코트", "테니스장", null, "ISSUE20B", List.of())));
    LocalDate date = LocalDate.of(2026, 12, 1);

    store.save(facility, date, "{\"facilityStatus\":\"첫 안내\"}");
    var first = joined(key);
    assertThat(first).hasSize(2);
    assertThat(first)
        .extracting(row -> row.get("facility_id"))
        .containsOnly(first.getFirst().get("facility_id"));
    assertThat(
            jdbc.queryForObject(
                "SELECT info_json->>'$.facilityStatus' FROM facility WHERE source_key = ?",
                String.class,
                key))
        .isEqualTo("첫 안내");
    jdbc.update(
        "UPDATE facility SET info_json = JSON_OBJECT('fixture', 1) WHERE source_key = ?", key);
    store.save(facility, date, "{\"facilityStatus\":\"새 자동 안내\"}");

    assertThat(joined(key)).isEqualTo(first);
    assertThat(
            jdbc.queryForObject(
                "SELECT JSON_EXTRACT(info_json, '$.fixture') FROM facility WHERE source_key = ?",
                String.class,
                key))
        .isEqualTo("1");
    assertThat(
            jdbc.queryForObject(
                "SELECT CAST(close_time AS CHAR) FROM facility WHERE source_key = ?",
                String.class,
                key))
        .isEqualTo("24:00:00");
  }

  @Test
  @DisplayName("실제 원본 파일을 적재하면 집계가 맞고 물리 코트마다 공간 한 건을 저장한다")
  void loadsEntireSnapshot(CapturedOutput output) throws Exception {
    var path = Path.of("..", "data", "raw", "서울시 체육시설 공공서비스예약 정보.json");
    var loader =
        new FacilitySeedLoader(
            mapper, converter, store, noticeParser, path.toString(), "2026-12-01");

    loader.run(new DefaultApplicationArguments());

    assertThat(output)
        .containsPattern(
            "facility seed complete total=757 excluded=249 succeeded=[1-9]\\d* held=[1-9]\\d* failed=0");
    assertThat(output)
        .containsPattern(
            "facility fees parsed=[1-9]\\d* storedFacilities=46 complete=\\d+ unconfirmed=\\d+ deferredFacilities=\\d+ ratePercent=");
    assertThat(
            jdbc.queryForObject(
                """
        SELECT COUNT(*) FROM space
        WHERE weekday_svc_id = 'S261109093917123957'
          AND weekend_svc_id = 'S261109113122969033'
        """,
                Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForList(
                """
        SELECT s.name FROM space s JOIN facility f ON f.id = s.facility_id
        WHERE f.name = '광나루 한강공원 테니스장' ORDER BY s.name
        """,
                String.class))
        .containsExactly(
            "광나루 한강공원 테니스장 3번 코트",
            "광나루 한강공원 테니스장 4번 코트",
            "광나루 한강공원 테니스장 5번 코트",
            "광나루 한강공원 테니스장 6번 코트",
            "광나루 한강공원 테니스장 7번 코트");
  }

  private List<Map<String, Object>> joined(String key) {
    return jdbc.queryForList(
        """
        SELECT f.id AS facility_id, s.id AS space_id, s.space_no, s.weekday_svc_id, s.weekend_svc_id
        FROM facility f JOIN space s ON s.facility_id = f.id
        WHERE f.source_key = ? ORDER BY s.space_no
        """,
        key);
  }
}
