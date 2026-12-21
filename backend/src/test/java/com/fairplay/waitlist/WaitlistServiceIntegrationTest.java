package com.fairplay.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** 커밋과 롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WaitlistServiceIntegrationTest {

  @Autowired WaitlistService waitlistService;
  @Autowired WaitlistRepository waitlistRepository;
  @Autowired JdbcTemplate jdbcTemplate;

  private Long userId;
  private Long holderId;
  private Long spaceId;
  private int sequence;

  @BeforeEach
  void setUp() {
    deleteAll();
    userId = insertUser();
    holderId = insertUser();
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('waitlist-test', '테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01')");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', 'WAITLIST-TEST' FROM facility");
    spaceId = jdbcTemplate.queryForObject("SELECT id FROM space", Long.class);
  }

  /** 정합성 검사 뒤에, 컨텍스트를 함께 쓰는 다른 테스트가 slot·users를 지울 수 있게 행을 남기지 않는다. */
  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  @Test
  @DisplayName("마감된 슬롯이면 WAITING 대기와 이력 1행을 남기고 자리 수는 바꾸지 않는다")
  void registersOnFullSlot() {
    Long slotId = insertFullSlot(1);

    WaitlistResponse response = waitlistService.register(userId, slotId);

    assertThat(response.status()).isEqualTo(WaitlistStatus.WAITING);
    assertThat(response.rank()).isEqualTo(1);
    assertThat(response.ahead()).isZero();

    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM waitlist");
    assertThat(((Number) row.get("id")).longValue()).isEqualTo(response.waitlistId());
    assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(userId);
    assertThat(((Number) row.get("slot_id")).longValue()).isEqualTo(slotId);
    assertThat(row.get("status")).isEqualTo("WAITING");
    assertThat(row.get("offered_at")).isNull();
    assertThat(row.get("closed_at")).isNull();

    Map<String, Object> history = jdbcTemplate.queryForMap("SELECT * FROM status_history");
    assertThat(history.get("target_type")).isEqualTo("WAITLIST");
    assertThat(((Number) history.get("target_id")).longValue()).isEqualTo(response.waitlistId());
    assertThat(history.get("from_status")).isNull();
    assertThat(history.get("to_status")).isEqualTo("WAITING");
    assertThat(history.get("reason")).isNull();

    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  @Test
  @DisplayName("먼저 등록한 사람이 있으면 그 뒤 순번을 준다")
  void ranksInRegistrationOrder() {
    Long slotId = insertFullSlot(1);
    waitlistService.register(insertUser(), slotId);
    waitlistService.register(insertUser(), slotId);

    WaitlistResponse response = waitlistService.register(userId, slotId);

    assertThat(response.rank()).isEqualTo(3);
    assertThat(response.ahead()).isEqualTo(2);
  }

  @Test
  @DisplayName("예약할 수 있는 자리가 있으면 SLOT_AVAILABLE이고 아무것도 남기지 않는다")
  void rejectsWhenSeatRemains() {
    Long slotId = insertSlot(1, 1, 1, 0);

    assertRejected(slotId, ErrorCode.SLOT_AVAILABLE);
  }

  @Test
  @DisplayName("같은 슬롯에 이미 대기 중이면 WAITLIST_DUPLICATE다")
  void rejectsWhenAlreadyWaiting() {
    Long slotId = insertFullSlot(1);
    insertWaitlist(userId, slotId, "WAITING");

    assertRejected(slotId, ErrorCode.WAITLIST_DUPLICATE);
  }

  @Test
  @DisplayName("같은 슬롯의 대기가 OFFERED여도 WAITLIST_DUPLICATE다")
  void rejectsWhenAlreadyOffered() {
    Long slotId = insertSlot(1, 1, 0, 0);
    insertOffered(userId, slotId);

    assertRejected(slotId, ErrorCode.WAITLIST_DUPLICATE);
  }

  @Test
  @DisplayName("활성 대기가 3건이면 WAITLIST_LIMIT_EXCEEDED다")
  void rejectsFourthActiveWaitlist() {
    insertThreeWaitlists();

    assertRejected(insertFullSlot(4), ErrorCode.WAITLIST_LIMIT_EXCEEDED);
  }

  @Test
  @DisplayName("활성 대기가 2건이면 3번째는 등록할 수 있고, OFFERED도 3건에 포함된다")
  void countsOfferedTowardLimit() {
    Long offeredSlotId = insertSlot(1, 1, 0, 0);
    insertOffered(userId, offeredSlotId);
    insertWaitlist(userId, insertFullSlot(2), "WAITING");

    waitlistService.register(userId, insertFullSlot(3));

    assertRejected(insertFullSlot(4), ErrorCode.WAITLIST_LIMIT_EXCEEDED);
  }

  @Test
  @DisplayName("대기가 3건이면서 같은 슬롯에 이미 대기 중이면 WAITLIST_DUPLICATE가 먼저다")
  void prefersDuplicateOverLimit() {
    Long waitingSlotId = insertThreeWaitlists();

    assertRejected(waitingSlotId, ErrorCode.WAITLIST_DUPLICATE);
  }

  @Test
  @DisplayName("자리가 있어도 같은 슬롯에 내 예약이 있으면 WAITLIST_DUPLICATE가 먼저다")
  void prefersDuplicateOverAvailable() {
    Long slotId = insertSlot(1, 2, 1, 0);
    insertReservation(userId, slotId);

    assertRejected(slotId, ErrorCode.WAITLIST_DUPLICATE);
  }

  @Test
  @DisplayName("대기가 3건이면서 자리가 있으면 WAITLIST_LIMIT_EXCEEDED가 먼저다")
  void prefersLimitOverAvailable() {
    insertThreeWaitlists();

    assertRejected(insertSlot(4, 1, 1, 0), ErrorCode.WAITLIST_LIMIT_EXCEEDED);
  }

  @Test
  @DisplayName("OFFERED와 끝난 대기, 다른 슬롯의 대기는 순번에 세지 않는다")
  void excludesNonWaitingFromRank() {
    Long slotId = insertSlot(1, 1, 0, 0);
    insertOffered(insertUser(), slotId);
    insertWaitlist(insertUser(), slotId, "CANCELLED");
    insertWaitlist(insertUser(), slotId, "WAITING");
    insertWaitlist(insertUser(), insertFullSlot(2), "WAITING");

    WaitlistResponse response = waitlistService.register(userId, slotId);

    assertThat(response.rank()).isEqualTo(2);
    assertThat(response.ahead()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"OFFER_EXPIRED", "CANCELLED"})
  @DisplayName("끝난 대기면 같은 슬롯에 다시 등록할 수 있고 맨 뒤 순번을 받는다")
  void allowsReRegistrationAfterClosed(String closedStatus) {
    Long slotId = insertFullSlot(1);
    insertWaitlist(userId, slotId, closedStatus);
    insertWaitlist(insertUser(), slotId, "WAITING");

    WaitlistResponse response = waitlistService.register(userId, slotId);

    assertThat(response.rank()).isEqualTo(2);
    assertThat(count("waitlist")).isEqualTo(3);
  }

  @Test
  @DisplayName("같은 날 다른 슬롯에 내 예약이 있어도 등록할 수 있다")
  void ignoresDailyReservationLimit() {
    insertReservation(userId, insertSlot(1, 10, 1, 0, 0));
    Long slotId = insertSlot(1, 14, 1, 0, 0);
    insertReservation(holderId, slotId);

    assertThat(waitlistService.register(userId, slotId).rank()).isEqualTo(1);
  }

  @Test
  @DisplayName("승계 처리 중인 자리만 있으면 등록할 수 있다")
  void allowsWhenOnlyPendingAssignmentRemains() {
    Long slotId = insertSlot(1, 1, 0, 1);

    assertThat(waitlistService.register(userId, slotId).rank()).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
  }

  @Test
  @DisplayName("이미 시작한 슬롯이면 INVALID_STATE다 (DB 시각 기준)")
  void rejectsStartedSlot() {
    Long slotId = insertFullSlot(1);
    jdbcTemplate.update("UPDATE slot SET start_at = NOW(6) - INTERVAL 1 MINUTE");

    assertRejected(slotId, ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("운영 중이 아닌 슬롯이면 INVALID_STATE다")
  void rejectsInactiveSlot() {
    Long slotId = insertFullSlot(1);
    jdbcTemplate.update("UPDATE slot SET status = 'INACTIVE'");

    assertRejected(slotId, ErrorCode.INVALID_STATE);
  }

  @Test
  @DisplayName("없는 슬롯이면 NOT_FOUND, 없는 사용자면 UNAUTHORIZED다")
  void rejectsUnknownSlotOrUser() {
    Long slotId = insertFullSlot(1);

    assertRejected(slotId + 1000, ErrorCode.NOT_FOUND);
    assertRejected(holderId + 1000, slotId, ErrorCode.UNAUTHORIZED);
  }

  @Test
  @DisplayName("등록 시각이 같으면 id 순, 다르면 id와 상관없이 등록 시각 순으로 센다")
  void breaksTiesById() {
    Long slotId = insertFullSlot(1);
    Long first = insertWaitlist(insertUser(), slotId, "WAITING");
    Long second = insertWaitlist(insertUser(), slotId, "WAITING");
    Long earliest = insertWaitlist(insertUser(), slotId, "WAITING");
    jdbcTemplate.update("UPDATE waitlist SET created_at = '2026-12-01 10:00:00.000002'");
    jdbcTemplate.update(
        "UPDATE waitlist SET created_at = '2026-12-01 10:00:00.000001' WHERE id = ?", earliest);

    assertThat(waitlistRepository.countAhead(earliest)).isZero();
    assertThat(waitlistRepository.countAhead(first)).isEqualTo(1);
    assertThat(waitlistRepository.countAhead(second)).isEqualTo(2);
  }

  private void assertRejected(Long slotId, ErrorCode expected) {
    assertRejected(userId, slotId, expected);
  }

  /** 거절되면 대기도 이력도 늘지 않아야 한다. */
  private void assertRejected(Long requesterId, Long slotId, ErrorCode expected) {
    int waitlistsBefore = count("waitlist");
    int historiesBefore = count("status_history");

    assertThatThrownBy(() -> waitlistService.register(requesterId, slotId))
        .isInstanceOfSatisfying(
            BusinessException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));

    assertThat(count("waitlist")).isEqualTo(waitlistsBefore);
    assertThat(count("status_history")).isEqualTo(historiesBefore);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③. */
  private void assertConsistencyQueriesReturnNoRows() {
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s
                LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED')
                GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)
                """))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id
                WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1
                """))
        .as("② 1인 한도")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id
                HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')
                """))
        .as("③ 중복 승계")
        .isEmpty();
  }

  private void deleteAll() {
    for (String table :
        List.of(
            "status_history", "reservation", "waitlist", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  private Long insertUser() {
    String email = "wait-" + ++sequence + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 다른 사람이 정원 1자리를 예약한 슬롯. */
  private Long insertFullSlot(int daysLater) {
    Long slotId = insertSlot(daysLater, 1, 0, 0);
    insertReservation(holderId, slotId);
    return slotId;
  }

  private Long insertSlot(int daysLater, int capacity, int remaining, int pendingAssignment) {
    return insertSlot(daysLater, 10, capacity, remaining, pendingAssignment);
  }

  /** 슬롯 시각은 DB 시각 기준으로 만든다. */
  private Long insertSlot(
      int daysLater, int hour, int capacity, int remaining, int pendingAssignment) {
    String startAt =
        "TIMESTAMP(CURDATE()) + INTERVAL %d DAY + INTERVAL %d HOUR".formatted(daysLater, hour);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, 6000, ?, ?, ?)".formatted(startAt),
        spaceId,
        capacity,
        remaining,
        pendingAssignment);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private void insertReservation(Long reserverId, Long slotId) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, 'CONFIRMED')",
        "FP-TEST-" + ++sequence,
        reserverId,
        slotId);
  }

  private Long insertWaitlist(Long waitingUserId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, ?)",
        waitingUserId,
        slotId,
        status);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM waitlist", Long.class);
  }

  /** 배정된 대기와 그 승계 임시 예약. */
  private void insertOffered(Long offeredUserId, Long slotId) {
    Long waitlistId = insertWaitlist(offeredUserId, slotId, "OFFERED");
    jdbcTemplate.update(
        "INSERT INTO reservation "
            + "(reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) + INTERVAL 10 MINUTE, 'HELD')",
        "FP-TEST-" + ++sequence,
        offeredUserId,
        slotId,
        waitlistId);
  }

  /** 1~3일 뒤 마감 슬롯 3곳에 내 대기를 만들고 첫 슬롯을 돌려준다. */
  private Long insertThreeWaitlists() {
    Long firstSlotId = insertFullSlot(1);
    insertWaitlist(userId, firstSlotId, "WAITING");
    insertWaitlist(userId, insertFullSlot(2), "WAITING");
    insertWaitlist(userId, insertFullSlot(3), "WAITING");
    return firstSlotId;
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }
}
