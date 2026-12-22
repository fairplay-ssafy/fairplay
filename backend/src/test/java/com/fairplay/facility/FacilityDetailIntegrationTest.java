package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.facility.dto.CancelPolicyResponse;
import com.fairplay.facility.dto.FacilityDetailResponse;
import com.fairplay.facility.dto.SpaceResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 오늘 운영 시간·최저가는 DB 오늘(CURDATE())로 판정하므로, 서비스 호출은 DB 시각을 {@link #DB_NOW}로 고정한 연결에서 한다
 * ({@link FacilitySearchIntegrationTest}와 같은 방법). GET 요청만 하므로 CSRF 토큰이 필요 없다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FacilityDetailIntegrationTest {

  private static final String DB_NOW = "2030-06-15 12:00:00";
  private static final String EMAIL_PREFIX = "facility-detail-";
  private static final String INFO_JSON =
      "{\"hours\":[{\"season\":\"하절기\",\"dayType\":\"평일\",\"open\":\"06:00\",\"close\":\"22:00\"}],"
          + "\"fees\":[{\"label\":\"평일 1시간\",\"amount\":3000}],"
          + "\"feeNote\":\"감면 대상은 서울시 공공서비스예약 기준\"}";

  @Autowired FacilityService facilityService;
  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired TransactionTemplate transactionTemplate;

  private int sequence;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  /** favorite·waitlist가 users·facility를 참조하므로, 컨텍스트를 함께 쓰는 다른 테스트가 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    for (String table :
        List.of(
            "favorite",
            "notification",
            "payment",
            "reservation",
            "waitlist",
            "slot",
            "space",
            "facility")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    jdbcTemplate.update(
        "DELETE FROM event_log WHERE user_id IN "
            + "(SELECT id FROM users WHERE email LIKE '"
            + EMAIL_PREFIX
            + "%')");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%'");
  }

  @Test
  @DisplayName("시설 값을 그대로 주고, 주소는 구 + 시설명, 거리는 null, 취소 정책은 정책값 1시간 전·전액 환불이다")
  void mapsFacilityFields() {
    Long facilityId = insertFullFacility("응봉공원 테니스장", "성동구", "ACTIVE");
    insertSpace(facilityId, 1, "테니스장");

    FacilityDetailResponse detail = read(null, facilityId);

    assertThat(detail.facilityId()).isEqualTo(facilityId);
    assertThat(detail.name()).isEqualTo("응봉공원 테니스장");
    assertThat(detail.areaName()).isEqualTo("성동구");
    assertThat(detail.displayAddress()).isEqualTo("성동구 응봉공원 테니스장");
    assertThat(detail.lat()).isEqualTo(37.5521);
    assertThat(detail.lng()).isEqualTo(127.0321);
    assertThat(detail.distanceKm()).isNull();
    assertThat(detail.phone()).isEqualTo("02-000-0000");
    assertThat(detail.imageUrl()).isEqualTo("/images/facility/demo.jpg");
    assertThat(detail.payType()).isEqualTo("PAID");
    assertThat(detail.targetInfo()).isEqualTo("제한없음");
    assertThat(detail.cancelPolicy()).isEqualTo(new CancelPolicyResponse(1, "FULL"));
    assertThat(detail.sourceUrl()).isEqualTo("https://yeyak.seoul.go.kr/test");
    assertThat(detail.sourceUpdatedAt()).isEqualTo(LocalDate.parse("2026-12-07"));
  }

  @Test
  @DisplayName("info는 info_json을 그대로 주고, info_json과 선택 컬럼이 NULL이면 info는 빈 객체, 나머지는 null이다")
  void mapsInfoAndNullableFields() {
    Long full = insertFullFacility("정보 있는 시설", "중구", "ACTIVE");
    insertSpace(full, 1, "테니스장");
    Long bare = insertFacility("정보 없는 시설", "중구", "ACTIVE");
    insertSpace(bare, 1, "테니스장");

    FacilityDetailResponse withInfo = read(null, full);
    FacilityDetailResponse withoutInfo = read(null, bare);

    assertThat(withInfo.info().get("feeNote").asText()).isEqualTo("감면 대상은 서울시 공공서비스예약 기준");
    assertThat(withInfo.info().get("hours").get(0).get("season").asText()).isEqualTo("하절기");
    assertThat(withInfo.info().get("fees").get(0).get("amount").asInt()).isEqualTo(3000);
    assertThat(withInfo.info().has("facilityStatus")).isFalse();
    assertThat(withoutInfo.info().isObject()).isTrue();
    assertThat(withoutInfo.info().isEmpty()).isTrue();
    assertThat(withoutInfo.phone()).isNull();
    assertThat(withoutInfo.imageUrl()).isNull();
    assertThat(withoutInfo.targetInfo()).isNull();
    assertThat(withoutInfo.sourceUrl()).isNull();
  }

  @Test
  @DisplayName("spaces는 ACTIVE 공간만 공간 번호 순으로 준다")
  void listsActiveSpacesInOrder() {
    Long facilityId = insertFacility("테스트 시설", "중구", "ACTIVE");
    Long third = insertSpace(facilityId, 3, "풋살장");
    Long first = insertSpace(facilityId, 1, "테니스장");
    insertSpace(facilityId, 2, "테니스장", "INACTIVE");

    assertThat(read(null, facilityId).spaces())
        .containsExactly(
            new SpaceResponse(first, 1, "테니스장1", "테니스장"),
            new SpaceResponse(third, 3, "풋살장3", "풋살장"));
  }

  @Test
  @DisplayName("ACTIVE 공간이 없으면 404가 아니라 빈 spaces를 주고, 닫힌 공간의 오늘 슬롯은 운영 시간·최저가에 세지 않는다")
  void returnsEmptySpaces() {
    Long facilityId = insertFacility("공간 닫힌 시설", "중구", "ACTIVE");
    Long closed = insertSpace(facilityId, 1, "테니스장", "INACTIVE");
    insertSlot(closed, "2030-06-15 14:00:00", "2030-06-15 16:00:00", 6000, 1, "ACTIVE");

    FacilityDetailResponse detail = read(null, facilityId);

    assertThat(detail.spaces()).isEmpty();
    assertThat(detail.todayOpenTime()).isNull();
    assertThat(detail.todayCloseTime()).isNull();
    assertThat(detail.minPrice()).isNull();
  }

  @Test
  @DisplayName("오늘 운영 시간·최저가는 DB 오늘의 ACTIVE 공간 ACTIVE 슬롯에서 구하고, 지난 슬롯과 마감 슬롯도 센다")
  void summarizesTodaySlots() {
    Long facilityId = insertFacility("테스트 시설", "중구", "ACTIVE");
    Long court1 = insertSpace(facilityId, 1, "테니스장");
    Long court2 = insertSpace(facilityId, 2, "테니스장");
    Long closed = insertSpace(facilityId, 3, "테니스장", "INACTIVE");
    insertSlot(court1, "2030-06-15 06:00:00", "2030-06-15 08:00:00", 8000, 1, "ACTIVE"); // 지난 슬롯
    insertSlot(court1, "2030-06-15 14:00:00", "2030-06-15 16:00:00", 6000, 0, "ACTIVE"); // 마감
    insertSlot(court2, "2030-06-15 18:00:00", "2030-06-15 20:00:00", 7000, 1, "ACTIVE");
    insertSlot(court2, "2030-06-15 20:00:00", "2030-06-15 22:00:00", 1000, 1, "INACTIVE");
    insertSlot(closed, "2030-06-15 04:00:00", "2030-06-15 06:00:00", 500, 1, "ACTIVE");
    insertSlot(court1, "2030-06-14 04:00:00", "2030-06-14 23:00:00", 500, 1, "ACTIVE"); // 어제
    insertSlot(court1, "2030-06-16 04:00:00", "2030-06-16 23:00:00", 500, 1, "ACTIVE"); // 내일

    FacilityDetailResponse detail = read(null, facilityId);

    assertThat(detail.todayOpenTime()).isEqualTo("06:00");
    assertThat(detail.todayCloseTime()).isEqualTo("20:00");
    assertThat(detail.minPrice()).isEqualTo(6000);
  }

  @Test
  @DisplayName("오늘 마지막 슬롯이 다음 날 00:00에 끝나면 끝 시각은 24:00이다")
  void showsMidnightAs24() {
    Long facilityId = insertFacility("테스트 시설", "중구", "ACTIVE");
    Long space = insertSpace(facilityId, 1, "테니스장");
    insertSlot(space, "2030-06-15 09:30:00", "2030-06-15 11:30:00", 6000, 1, "ACTIVE");
    insertSlot(space, "2030-06-15 22:00:00", "2030-06-16 00:00:00", 6000, 1, "ACTIVE");

    FacilityDetailResponse detail = read(null, facilityId);

    assertThat(detail.todayOpenTime()).isEqualTo("09:30");
    assertThat(detail.todayCloseTime()).isEqualTo("24:00");
  }

  @Test
  @DisplayName("오늘 슬롯이 없으면 운영 시간·최저가는 셋 다 null이다")
  void returnsNullSummaryWithoutTodaySlots() {
    Long facilityId = insertFacility("테스트 시설", "중구", "ACTIVE");
    Long space = insertSpace(facilityId, 1, "테니스장");
    insertSlot(space, "2030-06-16 08:00:00", "2030-06-16 10:00:00", 6000, 1, "ACTIVE");

    FacilityDetailResponse detail = read(null, facilityId);

    assertThat(detail.todayOpenTime()).isNull();
    assertThat(detail.todayCloseTime()).isNull();
    assertThat(detail.minPrice()).isNull();
    assertThat(detail.spaces()).hasSize(1);
  }

  @Test
  @DisplayName("favorite은 본인의 ACTIVE 즐겨찾기만 true이고, 해제했거나 남의 것이거나 비로그인이면 false다")
  void marksOwnActiveFavorite() {
    Long userId = insertUser();
    Long otherId = insertUser();
    Long mine = insertFacility("내 즐겨찾기", "중구", "ACTIVE");
    insertSpace(mine, 1, "테니스장");
    Long released = insertFacility("해제한 즐겨찾기", "중구", "ACTIVE");
    insertSpace(released, 1, "테니스장");
    Long othersOnly = insertFacility("남의 즐겨찾기", "중구", "ACTIVE");
    insertSpace(othersOnly, 1, "테니스장");
    insertFavorite(userId, mine, "ACTIVE");
    insertFavorite(otherId, mine, "ACTIVE");
    insertFavorite(userId, released, "INACTIVE");
    insertFavorite(otherId, othersOnly, "ACTIVE");

    assertThat(read(userId, mine).favorite()).isTrue();
    assertThat(read(userId, released).favorite()).isFalse();
    assertThat(read(userId, othersOnly).favorite()).isFalse();
    assertThat(read(null, mine).favorite()).isFalse();
  }

  @Test
  @DisplayName("없는 시설이나 HIDDEN 시설이면 NOT_FOUND다")
  void throwsNotFound() {
    Long hidden = insertFullFacility("숨긴 시설", "중구", "HIDDEN");
    insertSpace(hidden, 1, "테니스장");

    assertThatThrownBy(() -> read(null, hidden))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_FOUND);
    assertThatThrownBy(() -> read(null, hidden + 1000))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("로그인 없이 GET /api/facilities/{id}를 부르면 200과 필드 20개를 주고, 빈 값은 키를 두고 null이다")
  void allowsAnonymousRequest() throws Exception {
    Long facilityId = insertFacility("응봉공원 테니스장", "성동구", "ACTIVE");
    Long space = insertSpace(facilityId, 1, "테니스장");

    mockMvc
        .perform(get("/api/facilities/" + facilityId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(20))
        .andExpect(jsonPath("$.data.facilityId").value(facilityId))
        .andExpect(jsonPath("$.data.displayAddress").value("성동구 응봉공원 테니스장"))
        .andExpect(jsonPath("$.data.distanceKm").isEmpty())
        .andExpect(jsonPath("$.data.phone").isEmpty())
        .andExpect(jsonPath("$.data.favorite").value(false))
        .andExpect(jsonPath("$.data.spaces[0].spaceId").value(space))
        .andExpect(jsonPath("$.data.info").isMap())
        .andExpect(jsonPath("$.data.info.length()").value(0))
        .andExpect(jsonPath("$.data.cancelPolicy.hoursBefore").value(1))
        .andExpect(jsonPath("$.data.cancelPolicy.refund").value("FULL"))
        .andExpect(jsonPath("$.data.sourceUpdatedAt").value("2026-12-01"));
  }

  @Test
  @DisplayName("HIDDEN 시설을 GET으로 부르면 404 NOT_FOUND다")
  void returns404ForHidden() throws Exception {
    Long hidden = insertFacility("숨긴 시설", "중구", "HIDDEN");
    insertSpace(hidden, 1, "테니스장");

    mockMvc
        .perform(get("/api/facilities/" + hidden))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  /**
   * DB 시각을 {@link #DB_NOW}로 고정하고 상세를 읽는다.
   *
   * <p>SET timestamp는 그 연결에만 적용되므로 트랜잭션으로 묶어 서비스가 같은 연결을 쓰게 한다. 연결은 풀로 돌아가므로 실패해도 되돌린다.
   */
  private FacilityDetailResponse read(Long userId, Long facilityId) {
    return transactionTemplate.execute(
        status -> {
          try {
            jdbcTemplate.update("SET timestamp = UNIX_TIMESTAMP(?)", DB_NOW);
            assertThat(isDbTime()).as("DB 시각 고정").isTrue();
            FacilityDetailResponse response = facilityService.getFacility(userId, facilityId);
            assertThat(isDbTime()).as("조회 뒤에도 같은 연결").isTrue();
            return response;
          } finally {
            jdbcTemplate.update("SET timestamp = DEFAULT");
          }
        });
  }

  private boolean isDbTime() {
    return jdbcTemplate.queryForObject(
        "SELECT NOW(6) = CAST(? AS DATETIME(6))", Boolean.class, DB_NOW);
  }

  /** 필수 컬럼만 채운다. 선택 컬럼(phone, image_path, target_info, info_json, source_url)은 NULL이다. */
  private Long insertFacility(String name, String areaName, String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at, status) "
            + "VALUES (?, ?, ?, 37.5521, 127.0321, 'PAID', '2026-12-01', ?)",
        "detail-test-" + (++sequence),
        name,
        areaName,
        status);
    return lastId("facility");
  }

  /** 선택 컬럼까지 모두 채운다. notice_text도 넣지만 응답에는 내리지 않는다. */
  private Long insertFullFacility(String name, String areaName, String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, phone, image_path, pay_type, "
            + "target_info, info_json, notice_text, source_url, source_updated_at, status) "
            + "VALUES (?, ?, ?, 37.5521, 127.0321, '02-000-0000', '/images/facility/demo.jpg', 'PAID', "
            + "'제한없음', ?, '안내문 원문', 'https://yeyak.seoul.go.kr/test', '2026-12-07', ?)",
        "detail-test-" + (++sequence),
        name,
        areaName,
        INFO_JSON,
        status);
    return lastId("facility");
  }

  private Long insertSpace(Long facilityId, int spaceNo, String sport) {
    return insertSpace(facilityId, spaceNo, sport, "ACTIVE");
  }

  private Long insertSpace(Long facilityId, int spaceNo, String sport, String status) {
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id, status) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
        facilityId,
        sport + spaceNo,
        spaceNo,
        sport,
        "DETAIL-TEST-" + (++sequence),
        status);
    return lastId("space");
  }

  /** 정원 1. remaining이 0이면 마감이다. */
  private void insertSlot(
      Long spaceId, String startAt, String endAt, int price, int remaining, String status) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, status) "
            + "VALUES (?, ?, ?, ?, 1, ?, ?)",
        spaceId,
        startAt,
        endAt,
        price,
        remaining,
        status);
  }

  private void insertFavorite(Long userId, Long facilityId, String status) {
    jdbcTemplate.update(
        "INSERT INTO favorite (user_id, facility_id, status) VALUES (?, ?, ?)",
        userId,
        facilityId,
        status);
  }

  private Long insertUser() {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '사용자', NOW(6))",
        EMAIL_PREFIX + (++sequence) + "@example.com");
    return lastId("users");
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
