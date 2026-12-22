package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.facility.dto.SlotListResponse;
import com.fairplay.facility.dto.SlotResponse;
import com.fairplay.facility.dto.SlotState;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
 * 날짜 기본값·범위와 지난 슬롯 판정은 DB 시각(CURDATE(), NOW(6))으로 하므로, 서비스 호출은 DB 시각을 {@link #DB_NOW}로 고정한
 * 연결에서 한다 ({@link FacilityDetailIntegrationTest}와 같은 방법). HTTP 요청은 고정할 수 없어 실제 DB 날짜 기준으로 데이터를
 * 넣는다. GET 요청만 하므로 CSRF 토큰이 필요 없다.
 *
 * <p>슬롯 카운터는 불변식 ①(정원 = remaining + pending_assignment + 진행 중 예약)에 맞게 넣고, 불변식을 일부러 깨는 테스트가 아니면
 * 끝에서 정합성 검사 쿼리 ①·③이 0행인지 확인한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FacilitySlotListIntegrationTest {

  private static final String DB_NOW = "2030-06-15 12:00:00";
  private static final LocalDate TODAY = LocalDate.parse("2030-06-15");
  private static final String EMAIL_PREFIX = "facility-slot-";

  @Autowired FacilityService facilityService;
  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired TransactionTemplate transactionTemplate;

  private int sequence;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  /** reservation·waitlist가 users·slot을 참조하므로, 컨텍스트를 함께 쓰는 다른 테스트가 지울 수 있게 남기지 않는다. */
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

  // ---- state 5종 ----

  @Test
  @DisplayName("시작 시각이 DB 지금 이전이거나 같으면 자리가 있거나 내 예약이 있어도 PAST이고 my* 필드는 null이다")
  void marksStartedSlotsAsPast() {
    Long userId = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long earlier = insertSlot(space, "2030-06-15 08:00:00", 1, 0, 0); // 내 확정 예약
    insertReservation(userId, earlier, "CONFIRMED");
    insertSlot(space, "2030-06-15 10:00:00", 1, 1, 0); // 자리 있음
    insertSlot(space, "2030-06-15 12:00:00", 1, 1, 0); // 정확히 지금 시작

    List<SlotResponse> items = read(userId, space, TODAY).items();

    assertThat(items).extracting(SlotResponse::state).containsOnly(SlotState.PAST);
    assertThat(items).hasSize(3);
    assertThat(items.get(0).myReservationId()).isNull();
    assertInvariants();
  }

  @Test
  @DisplayName("내 HELD·CONFIRMED 예약이 있는 슬롯은 MY_RESERVATION이고 myReservationId를 준다")
  void marksMyReservation() {
    Long heldUser = insertUser();
    Long confirmedUser = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long slot1 = insertSlot(space, "2030-06-15 14:00:00", 2, 0, 0);
    Long held = insertReservation(heldUser, slot1, "HELD");
    Long confirmed = insertReservation(confirmedUser, slot1, "CONFIRMED");

    SlotResponse asHeld = read(heldUser, space, TODAY).items().get(0);
    SlotResponse asConfirmed = read(confirmedUser, space, TODAY).items().get(0);

    assertThat(asHeld.state()).isEqualTo(SlotState.MY_RESERVATION);
    assertThat(asHeld.myReservationId()).isEqualTo(held);
    assertThat(asHeld.myWaitlistId()).isNull();
    assertThat(asHeld.myRank()).isNull();
    assertThat(asHeld.myAhead()).isNull();
    assertThat(asConfirmed.state()).isEqualTo(SlotState.MY_RESERVATION);
    assertThat(asConfirmed.myReservationId()).isEqualTo(confirmed);
    assertInvariants();
  }

  @Test
  @DisplayName("내 예약이 취소·만료됐거나 남의 예약이면 MY_RESERVATION이 아니다")
  void ignoresClosedOrOthersReservations() {
    Long userId = insertUser();
    Long otherId = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long cancelled = insertSlot(space, "2030-06-15 14:00:00", 1, 1, 0);
    insertReservation(userId, cancelled, "CANCELLED");
    Long expired = insertSlot(space, "2030-06-15 16:00:00", 1, 1, 0);
    insertReservation(userId, expired, "EXPIRED");
    Long others = insertSlot(space, "2030-06-15 18:00:00", 1, 0, 0);
    insertReservation(otherId, others, "CONFIRMED");

    assertThat(read(userId, space, TODAY).items())
        .extracting(SlotResponse::state)
        .containsExactly(SlotState.AVAILABLE, SlotState.AVAILABLE, SlotState.FULL);
    assertInvariants();
  }

  @Test
  @DisplayName("내 WAITING 대기가 있으면 MY_WAITLIST이고 myAhead는 먼저 등록한 WAITING 수, myRank는 그 + 1이다")
  void marksMyWaitlistWithRank() {
    Long me = insertUser();
    Long reserver = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long slot = insertSlot(space, "2030-06-15 20:00:00", 1, 0, 0);
    insertReservation(reserver, slot, "CONFIRMED");
    insertWaitlist(insertUser(), slot, "WAITING", "2030-06-15 09:00:00");
    insertWaitlist(insertUser(), slot, "WAITING", "2030-06-15 09:10:00");
    // 같은 등록 시각이면 id가 작은 쪽이 앞이다
    insertWaitlist(insertUser(), slot, "WAITING", "2030-06-15 09:20:00");
    Long mine = insertWaitlist(me, slot, "WAITING", "2030-06-15 09:20:00");
    insertWaitlist(insertUser(), slot, "WAITING", "2030-06-15 09:30:00"); // 내 뒤
    insertWaitlist(insertUser(), slot, "CANCELLED", "2030-06-15 08:00:00"); // 순번·인원에 안 셈

    SlotResponse item = read(me, space, TODAY).items().get(0);

    assertThat(item.state()).isEqualTo(SlotState.MY_WAITLIST);
    assertThat(item.myWaitlistId()).isEqualTo(mine);
    assertThat(item.myAhead()).isEqualTo(3);
    assertThat(item.myRank()).isEqualTo(4);
    assertThat(item.myReservationId()).isNull();
    assertThat(item.waitingCount()).isEqualTo(5);
    assertInvariants();
  }

  @Test
  @DisplayName("자리가 남았고 내 예약·대기가 없으면 AVAILABLE이고 my* 필드는 모두 null이다")
  void marksAvailable() {
    Long userId = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    insertSlot(space, "2030-06-15 14:00:00", 1, 1, 0);

    SlotResponse item = read(userId, space, TODAY).items().get(0);

    assertThat(item.state()).isEqualTo(SlotState.AVAILABLE);
    assertThat(item.waitingCount()).isZero();
    assertThat(item.myReservationId()).isNull();
    assertThat(item.myWaitlistId()).isNull();
    assertThat(item.myRank()).isNull();
    assertThat(item.myAhead()).isNull();
    assertInvariants();
  }

  @Test
  @DisplayName("remaining이 0이면 승계 중인 자리(pending_assignment)가 있어도 FULL이고 대기 인원은 WAITING만 센다")
  void marksFullAndCountsWaitingOnly() {
    Long userId = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long full = insertSlot(space, "2030-06-15 14:00:00", 1, 0, 0);
    insertReservation(insertUser(), full, "CONFIRMED");
    insertWaitlist(insertUser(), full, "WAITING", "2030-06-15 09:00:00");
    insertWaitlist(insertUser(), full, "WAITING", "2030-06-15 09:10:00");
    insertSlot(space, "2030-06-15 16:00:00", 1, 0, 1); // 승계 처리 대기 중

    List<SlotResponse> items = read(userId, space, TODAY).items();

    assertThat(items)
        .extracting(SlotResponse::state)
        .containsExactly(SlotState.FULL, SlotState.FULL);
    assertThat(items).extracting(SlotResponse::waitingCount).containsExactly(2, 0);
    assertInvariants();
  }

  @Test
  @DisplayName("자리를 배정받은(OFFERED) 사용자는 승계 HELD 예약이 있으므로 MY_RESERVATION이고 승계 예약 id를 준다")
  void marksOfferedUserAsMyReservation() {
    Long offered = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long slot = insertSlot(space, "2030-06-15 14:00:00", 1, 0, 0);
    Long waitlistId = insertWaitlist(offered, slot, "OFFERED", "2030-06-15 09:00:00");
    Long succession = insertSuccession(offered, slot, waitlistId);
    insertWaitlist(insertUser(), slot, "WAITING", "2030-06-15 09:10:00");

    SlotResponse item = read(offered, space, TODAY).items().get(0);

    assertThat(item.state()).isEqualTo(SlotState.MY_RESERVATION);
    assertThat(item.myReservationId()).isEqualTo(succession);
    assertThat(item.myWaitlistId()).isNull();
    assertThat(item.myRank()).isNull();
    assertThat(item.myAhead()).isNull();
    assertThat(item.waitingCount()).as("OFFERED는 대기 인원에 안 셈").isEqualTo(1);
    assertInvariants();
  }

  @Test
  @DisplayName("불변식이 깨져 승계 예약 없는 OFFERED 대기만 있으면 MY_WAITLIST이고 순번(myRank·myAhead)은 null이다")
  void marksOfferedWithoutReservationAsWaitlistWithoutRank() {
    Long offered = insertUser();
    Long space = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");
    Long slot = insertSlot(space, "2030-06-15 14:00:00", 1, 0, 1);
    Long waitlistId = insertWaitlist(offered, slot, "OFFERED", "2030-06-15 09:00:00");

    SlotResponse item = read(offered, space, TODAY).items().get(0);

    assertThat(item.state()).isEqualTo(SlotState.MY_WAITLIST);
    assertThat(item.myWaitlistId()).isEqualTo(waitlistId);
    assertThat(item.myRank()).isNull();
    assertThat(item.myAhead()).isNull();
  }

  // ---- 목록 조건 ----

  @Test
  @DisplayName("고른 공간·날짜의 ACTIVE 슬롯만 시작 시각 순으로 주고, 다음 날 00:00 시작 슬롯은 넣지 않는다")
  void listsActiveSlotsOfSpaceAndDateInOrder() {
    Long facilityId = insertFacility("ACTIVE");
    Long space = insertSpace(facilityId, 1, "ACTIVE");
    Long other = insertSpace(facilityId, 2, "ACTIVE");
    Long late = insertSlot(space, "2030-06-15 23:59:59", 1, 1, 0);
    Long first = insertSlot(space, "2030-06-15 00:00:00", 1, 1, 0);
    Long middle = insertSlot(space, "2030-06-15 18:00:00", 1, 1, 0);
    insertSlot(space, "2030-06-15 20:00:00", 1, 1, 0, "INACTIVE");
    insertSlot(space, "2030-06-14 22:00:00", 1, 1, 0);
    insertSlot(space, "2030-06-16 00:00:00", 1, 1, 0);
    insertSlot(other, "2030-06-15 14:00:00", 1, 1, 0);

    SlotListResponse response = read(null, facilityId, space, TODAY);

    assertThat(response.facilityId()).isEqualTo(facilityId);
    assertThat(response.spaceId()).isEqualTo(space);
    assertThat(response.date()).isEqualTo(TODAY);
    assertThat(response.items())
        .extracting(SlotResponse::slotId)
        .containsExactly(first, middle, late);
    SlotResponse item = response.items().get(1);
    assertThat(item.startAt()).isEqualTo(OffsetDateTime.parse("2030-06-15T18:00:00+09:00"));
    assertThat(item.endAt()).isEqualTo(OffsetDateTime.parse("2030-06-15T20:00:00+09:00"));
    assertThat(item.price()).isEqualTo(6000);
    assertInvariants();
  }

  @Test
  @DisplayName("spaceId가 없으면 ACTIVE 공간 중 공간 번호가 가장 작은 공간, date가 없으면 DB의 오늘이다")
  void defaultsToFirstActiveSpaceAndDbToday() {
    Long facilityId = insertFacility("ACTIVE");
    insertSpace(facilityId, 1, "INACTIVE");
    Long third = insertSpace(facilityId, 3, "ACTIVE");
    Long second = insertSpace(facilityId, 2, "ACTIVE");
    Long slot = insertSlot(second, "2030-06-15 14:00:00", 1, 1, 0);
    insertSlot(second, "2030-06-16 14:00:00", 1, 1, 0);
    insertSlot(third, "2030-06-15 14:00:00", 1, 1, 0);

    SlotListResponse response = read(null, facilityId, null, null);

    assertThat(response.spaceId()).isEqualTo(second);
    assertThat(response.date()).isEqualTo(TODAY);
    assertThat(response.items()).extracting(SlotResponse::slotId).containsExactly(slot);
  }

  @Test
  @DisplayName("date는 DB 오늘부터 +7일까지 받고, +7일의 슬롯은 시작 전이라 PAST가 아니다")
  void acceptsUpToSevenDaysAhead() {
    Long facilityId = insertFacility("ACTIVE");
    Long space = insertSpace(facilityId, 1, "ACTIVE");
    insertSlot(space, "2030-06-22 06:00:00", 1, 1, 0);

    SlotListResponse response = read(null, facilityId, space, TODAY.plusDays(7));

    assertThat(response.date()).isEqualTo(LocalDate.parse("2030-06-22"));
    assertThat(response.items())
        .extracting(SlotResponse::state)
        .containsExactly(SlotState.AVAILABLE);
  }

  @Test
  @DisplayName("ACTIVE 공간이 없고 spaceId도 없으면 404가 아니라 spaceId null, 빈 items다")
  void returnsEmptyWithoutActiveSpace() {
    Long facilityId = insertFacility("ACTIVE");
    insertSpace(facilityId, 1, "INACTIVE");

    SlotListResponse response = read(null, facilityId, null, null);

    assertThat(response.facilityId()).isEqualTo(facilityId);
    assertThat(response.spaceId()).isNull();
    assertThat(response.date()).isEqualTo(TODAY);
    assertThat(response.items()).isEmpty();
  }

  // ---- 오류 ----

  @Test
  @DisplayName("없는 시설이나 HIDDEN 시설이면 NOT_FOUND다")
  void throwsNotFoundForFacility() {
    Long hidden = insertFacility("HIDDEN");
    Long space = insertSpace(hidden, 1, "ACTIVE");

    assertErrorCode(() -> read(null, hidden, null, null), ErrorCode.NOT_FOUND);
    assertErrorCode(() -> read(null, hidden, space, TODAY), ErrorCode.NOT_FOUND);
    assertErrorCode(() -> read(null, hidden + 1000, null, null), ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("spaceId가 다른 시설의 공간이거나 없는 공간이거나 INACTIVE 공간이면 NOT_FOUND다")
  void throwsNotFoundForSpace() {
    Long facilityId = insertFacility("ACTIVE");
    insertSpace(facilityId, 1, "ACTIVE");
    Long inactive = insertSpace(facilityId, 2, "INACTIVE");
    Long othersSpace = insertSpace(insertFacility("ACTIVE"), 1, "ACTIVE");

    assertErrorCode(() -> read(null, facilityId, othersSpace, TODAY), ErrorCode.NOT_FOUND);
    assertErrorCode(() -> read(null, facilityId, inactive, TODAY), ErrorCode.NOT_FOUND);
    assertErrorCode(() -> read(null, facilityId, othersSpace + 1000, TODAY), ErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("date가 DB 오늘보다 앞이거나 +7일보다 뒤면 INVALID_INPUT이고 fields에 date를 준다")
  void rejectsDateOutOfRange() {
    Long facilityId = insertFacility("ACTIVE");
    Long space = insertSpace(facilityId, 1, "ACTIVE");

    for (LocalDate date : List.of(TODAY.minusDays(1), TODAY.plusDays(8))) {
      assertThatThrownBy(() -> read(null, facilityId, space, date))
          .isInstanceOfSatisfying(
              BusinessException.class,
              e -> {
                assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
                assertThat(((InvalidInputData) e.getData()).fields())
                    .extracting(InvalidInputData.FieldMessage::field)
                    .containsExactly("date");
              });
    }
  }

  // ---- HTTP (DB 시각을 고정할 수 없어 실제 DB 날짜 기준) ----

  @Test
  @DisplayName("로그인 없이 슬롯 목록을 부르면 200이고, 시각은 +09:00, 슬롯 필드 10개에 해당 없는 my*는 키를 두고 null이다")
  void allowsAnonymousRequest() throws Exception {
    LocalDate tomorrow = dbToday().plusDays(1);
    Long facilityId = insertFacility("ACTIVE");
    Long space = insertSpace(facilityId, 1, "ACTIVE");
    Long slot = insertSlot(space, tomorrow + " 06:00:00", 1, 1, 0);
    insertReservation(insertUser(), insertSlot(space, tomorrow + " 08:00:00", 1, 0, 0), "HELD");

    mockMvc
        .perform(get("/api/facilities/" + facilityId + "/slots").param("date", tomorrow.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data.facilityId").value(facilityId))
        .andExpect(jsonPath("$.data.spaceId").value(space))
        .andExpect(jsonPath("$.data.date").value(tomorrow.toString()))
        .andExpect(jsonPath("$.data.items.length()").value(2))
        .andExpect(jsonPath("$.data.items[0].length()").value(10))
        .andExpect(jsonPath("$.data.items[0].slotId").value(slot))
        .andExpect(jsonPath("$.data.items[0].startAt").value(tomorrow + "T06:00:00+09:00"))
        .andExpect(jsonPath("$.data.items[0].endAt").value(tomorrow + "T08:00:00+09:00"))
        .andExpect(jsonPath("$.data.items[0].state").value("AVAILABLE"))
        .andExpect(jsonPath("$.data.items[0].myReservationId").isEmpty())
        .andExpect(jsonPath("$.data.items[0].myRank").isEmpty())
        .andExpect(jsonPath("$.data.items[1].state").value("FULL"))
        .andExpect(jsonPath("$.data.items[1].remaining").doesNotExist())
        .andExpect(jsonPath("$.data.items[1].pendingAssignment").doesNotExist());
  }

  @Test
  @DisplayName("HTTP로 범위 밖 date를 주면 400 INVALID_INPUT과 fields date를 준다")
  void returns400ForDateOutOfRange() throws Exception {
    Long facilityId = insertFacility("ACTIVE");
    insertSpace(facilityId, 1, "ACTIVE");

    mockMvc
        .perform(
            get("/api/facilities/" + facilityId + "/slots")
                .param("date", dbToday().plusDays(8).toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("date"));
  }

  @Test
  @DisplayName("HIDDEN 시설의 슬롯 목록을 HTTP로 부르면 404 NOT_FOUND다")
  void returns404ForHidden() throws Exception {
    Long hidden = insertFacility("HIDDEN");
    insertSpace(hidden, 1, "ACTIVE");

    mockMvc
        .perform(get("/api/facilities/" + hidden + "/slots"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  // ---- 도움 메서드 ----

  private SlotListResponse read(Long userId, Long spaceId, LocalDate date) {
    Long facilityId =
        jdbcTemplate.queryForObject(
            "SELECT facility_id FROM space WHERE id = ?", Long.class, spaceId);
    return read(userId, facilityId, spaceId, date);
  }

  /**
   * DB 시각을 {@link #DB_NOW}로 고정하고 슬롯 목록을 읽는다.
   *
   * <p>SET timestamp는 그 연결에만 적용되므로 트랜잭션으로 묶어 서비스가 같은 연결을 쓰게 한다. 연결은 풀로 돌아가므로 실패해도 되돌린다.
   */
  private SlotListResponse read(Long userId, Long facilityId, Long spaceId, LocalDate date) {
    return transactionTemplate.execute(
        status -> {
          try {
            jdbcTemplate.update("SET timestamp = UNIX_TIMESTAMP(?)", DB_NOW);
            assertThat(isDbTime()).as("DB 시각 고정").isTrue();
            SlotListResponse response = facilityService.getSlots(userId, facilityId, spaceId, date);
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

  private LocalDate dbToday() {
    return jdbcTemplate.queryForObject("SELECT CURDATE()", LocalDate.class);
  }

  private static void assertErrorCode(ThrowingCallable call, ErrorCode code) {
    assertThatThrownBy(call)
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(code);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①(슬롯 자리 수)·③(배정 대기 수 = 승계 임시 예약 수)이 0행이다. */
  private void assertInvariants() {
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active "
                    + "FROM slot s "
                    + "LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') "
                    + "GROUP BY s.id "
                    + "HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
        .as("불변식 ①")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id "
                    + "HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id "
                    + "AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .as("불변식 ③")
        .isEmpty();
  }

  private Long insertFacility(String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at, status) "
            + "VALUES (?, '테스트 시설', '중구', 37.5521, 127.0321, 'PAID', '2026-12-01', ?)",
        "slot-test-" + (++sequence),
        status);
    return lastId("facility");
  }

  private Long insertSpace(Long facilityId, int spaceNo, String status) {
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id, status) "
            + "VALUES (?, ?, ?, '테니스장', ?, ?)",
        facilityId,
        "테니스장" + spaceNo,
        spaceNo,
        "SLOT-TEST-" + (++sequence),
        status);
    return lastId("space");
  }

  private Long insertSlot(
      Long spaceId, String startAt, int capacity, int remaining, int pendingAssignment) {
    return insertSlot(spaceId, startAt, capacity, remaining, pendingAssignment, "ACTIVE");
  }

  /** 2시간 슬롯, 가격 6000. */
  private Long insertSlot(
      Long spaceId,
      String startAt,
      int capacity,
      int remaining,
      int pendingAssignment,
      String status) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, "
            + "pending_assignment, status) "
            + "VALUES (?, ?, CAST(? AS DATETIME) + INTERVAL 2 HOUR, 6000, ?, ?, ?, ?)",
        spaceId,
        startAt,
        startAt,
        capacity,
        remaining,
        pendingAssignment,
        status);
    return lastId("slot");
  }

  /** 일반 예약. HELD는 결제 기한이 필요해 모두 기한을 넣는다. */
  private Long insertReservation(Long userId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', '2030-06-15 12:10:00', ?)",
        "FP-SLOT-" + (++sequence),
        userId,
        slotId,
        status);
    return lastId("reservation");
  }

  /** 배정된 대기의 승계 임시 예약. */
  private Long insertSuccession(Long userId, Long slotId, Long waitlistId) {
    jdbcTemplate.update(
        "INSERT INTO reservation "
            + "(reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, '2030-06-15 12:10:00', 'HELD')",
        "FP-SLOT-" + (++sequence),
        userId,
        slotId,
        waitlistId);
    return lastId("reservation");
  }

  private Long insertWaitlist(Long userId, Long slotId, String status, String createdAt) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, created_at) VALUES (?, ?, ?, ?)",
        userId,
        slotId,
        status,
        createdAt);
    return lastId("waitlist");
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
