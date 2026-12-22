package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class FacilityFeeReviewApplierIntegrationTest {

  private static final String KEY = "review-applier-test";
  private static final String INFO =
      """
      {"hours":[{"season":"동절기","dayType":"평일","open":"09:00","close":"18:00"}],
       "fees":[{"label":"평일 1시간","amount":1000}],"feeNote":"안내"}
      """;

  @Autowired ObjectMapper mapper;
  @Autowired NamedParameterJdbcTemplate namedJdbc;
  @Autowired JdbcTemplate jdbc;
  @TempDir Path directory;

  private FacilityFeeReviewApplier applier;

  @BeforeEach
  void setUp() {
    applier = new FacilityFeeReviewApplier(mapper, namedJdbc);
    cleanUp();
    jdbc.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at,"
            + " info_json) VALUES (?, '검수 테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01', ?)",
        KEY,
        INFO);
    jdbc.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id)"
            + " SELECT id, '코트1', 1, '테니스장', 'REVIEW-TEST' FROM facility WHERE source_key = ?",
        KEY);
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM space WHERE weekday_svc_id = 'REVIEW-TEST'");
    jdbc.update("DELETE FROM facility WHERE source_key = ?", KEY);
  }

  @Test
  @DisplayName("hours와 image가 있으면 운영 시간을 바꾸고 사진 경로를 넣으며 다른 키는 보존하고 다시 적용해도 같다")
  void replacesHoursAndImage() throws IOException {
    Path review =
        review(
            """
            "hours":[{"season":"하절기","dayType":"평일","open":"06:00","close":"21:00"}],
            "image":{"sourceServiceId":"REVIEW-TEST","file":"REVIEW-TEST.jpg"}
            """);

    applier.apply(review);

    var applied = row();
    assertThat(applied.get("image_path")).isEqualTo("/images/facility/REVIEW-TEST.jpg");
    assertThat(mapper.readTree((String) applied.get("info_json")))
        .isEqualTo(
            mapper.readTree(
                """
                {"hours":[{"season":"하절기","dayType":"평일","open":"06:00","close":"21:00"}],
                 "fees":[{"label":"평일 1시간","amount":1000}],"feeNote":"안내"}
                """));

    applier.apply(review);

    assertThat(row()).isEqualTo(applied);
  }

  @Test
  @DisplayName("검수 항목에 fees·hours·image가 없으면 아무것도 바꾸지 않는다")
  void leavesAbsentKeysUntouched() throws IOException {
    var before = row();

    applier.apply(review("\"note\":\"변경 없음\""));

    assertThat(row()).isEqualTo(before);
  }

  @ParameterizedTest
  @ValueSource(strings = {"../a.jpg", "a/b.jpg", "a\\b.jpg", "..", ""})
  @DisplayName("image.file이 파일명이 아니면 적용하지 않고 실패한다")
  void rejectsPathInImageFile(String file) throws IOException {
    Path review = review("\"image\":{\"file\":" + mapper.writeValueAsString(file) + "}");

    assertThatThrownBy(() -> applier.apply(review))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("image.file");
    assertThat(row().get("image_path")).isNull();
  }

  private Path review(String keys) throws IOException {
    return Files.writeString(
        directory.resolve("review.json"),
        """
        {"facilities":[{"name":"검수 테스트 시설","area":"중구",
          "sourceServiceIds":["REVIEW-TEST"],%s}]}
        """
            .formatted(keys));
  }

  private Map<String, Object> row() {
    return jdbc.queryForMap("SELECT info_json, image_path FROM facility WHERE source_key = ?", KEY);
  }
}
