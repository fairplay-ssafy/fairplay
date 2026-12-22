package com.fairplay.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.config.ClockConfig;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** 저장소의 실제 원본·검수 파일로 demo profile을 띄워 확인한다. 기준 시각은 2026-12-22(화) 15시(서울). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@Import({TestcontainersConfiguration.class, DemoSeedIntegrationTest.FixedClock.class})
class DemoSeedIntegrationTest {

  private static final String WEEKEND =
      "(DAYOFWEEK(sl.start_at) IN (1, 7) OR sl.slot_date IN ('2026-12-25'))";

  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(Instant.parse("2026-12-22T06:00:00Z"), ClockConfig.SEOUL);
    }
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired DemoSeeder seeder;
  @Autowired com.fairplay.facility.FacilitySeedLoader loader;
  @Autowired MockMvc mvc;

  @Test
  @DisplayName("demo로 기동하면 오늘부터 8일치 2시간 슬롯이 정원 1(부하 테스트용 1개만 10)로 적재된다")
  void seedsSlotsForEightDays() {
    assertThat(count("SELECT COUNT(*) FROM slot")).isPositive();
    assertThat(
            jdbc.queryForObject(
                "SELECT CONCAT(MIN(slot_date), '/', MAX(slot_date)) FROM slot", String.class))
        .isEqualTo("2026-12-22/2026-12-29");
    assertThat(
            count(
                """
                SELECT COUNT(*) FROM slot
                WHERE capacity NOT IN (1, 10) OR pending_assignment <> 0
                   OR TIMESTAMPDIFF(MINUTE, start_at, end_at) <> 120
                """))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM slot WHERE capacity = 10 AND remaining = 10"))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("맞닿은 운영 구간은 합쳐 2시간 격자를 만들고, 공휴일은 주말 시간과 요금을 쓴다")
  void mergesWindowsAndTreatsHolidayAsWeekend() {
    assertThat(starts("2026-12-22"))
        .containsExactly("07:00", "09:00", "11:00", "13:00", "15:00", "17:00");
    assertThat(starts("2026-12-25"))
        .containsExactly("07:00", "09:00", "11:00", "13:00", "15:00", "17:00", "19:00");
    assertThat(sindorimPrices("2026-12-22")).containsExactly(10000);
    assertThat(sindorimPrices("2026-12-25")).containsExactly(13000);
  }

  @Test
  @DisplayName("가격은 요일별 1시간 요금의 2배이고 요금이 없는 시설·요일은 슬롯이 없다")
  void pricesAreTwiceHourlyFee() {
    String mismatched =
        """
        SELECT COUNT(*) FROM slot sl
        JOIN space s ON s.id = sl.space_id
        JOIN facility f ON f.id = s.facility_id
        LEFT JOIN JSON_TABLE(f.info_json, '$.fees[*]'
                  COLUMNS (label VARCHAR(50) PATH '$.label', amount INT PATH '$.amount')) fee
          ON fee.label = IF(%s, '주말·공휴일 1시간', '평일 1시간')
        WHERE fee.amount IS NULL OR sl.price <> fee.amount * 2
        """
            .formatted(WEEKEND);
    assertThat(count(mismatched)).isZero();
    // 검수 파일에 평일 요금만 있는 시설
    assertThat(slotCount("난우공원 테니스장", "NOT " + WEEKEND)).isPositive();
    assertThat(slotCount("난우공원 테니스장", WEEKEND)).isZero();
  }

  @Test
  @DisplayName("무료 시설의 슬롯 가격은 0이다")
  void freeSlotsCostNothing() {
    String free =
        """
        SELECT COUNT(*) FROM slot sl JOIN space s ON s.id = sl.space_id
        JOIN facility f ON f.id = s.facility_id WHERE f.pay_type = 'FREE'
        """;
    assertThat(count(free)).isPositive();
    assertThat(count(free + " AND sl.price <> 0")).isZero();
  }

  @Test
  @DisplayName("검수한 요금이 시설에 반영되고 이름이 같은 다른 시설에는 적용되지 않는다")
  void appliesReviewedFees() {
    assertThat(fee("신도림테니스장", "테니스장", "주말·공휴일 1시간")).containsExactly(6500);
    assertThat(fee("월드컵공원 테니스장", "테니스장", "주말·공휴일 1시간")).containsExactly(5200);
    assertThat(fee("보라매공원", "테니스장", "평일 1시간")).containsExactly(4000);
    assertThat(fee("보라매공원", "운동장", "평일 1시간")).doesNotContain(4000);
    assertThat(
            count(
                """
                SELECT COUNT(DISTINCT f.name) FROM slot sl
                JOIN space s ON s.id = sl.space_id JOIN facility f ON f.id = s.facility_id
                WHERE f.name IN ('삼청테니스장', '보라매공원', '선우공원', '난우공원 테니스장',
                  '서울어린이대공원 잔디축구장', '보라매공원 관리사무소.>인조잔디축구장', '신도림테니스장',
                  '월드컵공원 테니스장', '서울특별시 산악문화체험센터>난지천인조잔디축구장')
                """))
        .isEqualTo(9);
  }

  @Test
  @DisplayName("다시 실행해도 시설·슬롯·사용자가 늘거나 바뀌지 않고 검수 요금이 유지된다")
  void replayDoesNotDuplicate() throws Exception {
    var before = snapshot();

    loader.run(new DefaultApplicationArguments());
    seeder.run(new DefaultApplicationArguments());

    assertThat(snapshot()).isEqualTo(before);
  }

  @Test
  @DisplayName("시연 사용자 10명이 is_demo로 적재되고 설정 비밀번호로 로그인된다")
  void demoUsersCanLogIn() throws Exception {
    assertThat(count("SELECT COUNT(*) FROM users WHERE is_demo")).isEqualTo(10);
    mvc.perform(
            post("/api/auth/login")
                .with(csrf())
                .contentType("application/json")
                .content("{\"email\":\"minsu@demo.fairplay\",\"password\":\"fairplay-demo1\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.name").value("김민수"));
  }

  private Map<String, List<Map<String, Object>>> snapshot() {
    return Map.of(
        "facility", jdbc.queryForList("SELECT id, info_json FROM facility ORDER BY id"),
        "slot", jdbc.queryForList("SELECT * FROM slot ORDER BY id"),
        "users", jdbc.queryForList("SELECT * FROM users ORDER BY id"));
  }

  private int count(String sql) {
    return jdbc.queryForObject(sql, Integer.class);
  }

  private int slotCount(String facility, String condition) {
    return jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM slot sl JOIN space s ON s.id = sl.space_id
        JOIN facility f ON f.id = s.facility_id WHERE f.name = ? AND %s
        """
            .formatted(condition),
        Integer.class,
        facility);
  }

  private List<String> starts(String date) {
    return jdbc.queryForList(
        """
        SELECT DATE_FORMAT(sl.start_at, '%H:%i') FROM slot sl
        WHERE sl.space_id = (SELECT id FROM space WHERE weekday_svc_id = 'S261109093917123957')
          AND sl.slot_date = ?
        ORDER BY sl.start_at
        """,
        String.class, date);
  }

  private List<Integer> sindorimPrices(String date) {
    return jdbc.queryForList(
        """
        SELECT DISTINCT sl.price FROM slot sl
        WHERE sl.space_id = (SELECT id FROM space WHERE weekday_svc_id = 'S261109093917123957')
          AND sl.slot_date = ?
        """,
        Integer.class,
        date);
  }

  private List<Integer> fee(String facility, String sport, String label) {
    return jdbc.queryForList(
        """
        SELECT DISTINCT fee.amount FROM facility f
        JOIN space s ON s.facility_id = f.id AND s.sport = ?
        JOIN JSON_TABLE(f.info_json, '$.fees[*]'
             COLUMNS (label VARCHAR(50) PATH '$.label', amount INT PATH '$.amount')) fee
        WHERE f.name = ? AND fee.label = ?
        """,
        Integer.class,
        sport,
        facility,
        label);
  }
}
