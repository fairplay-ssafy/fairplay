package com.fairplay.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.MyWaitlistListResponse;
import com.fairplay.waitlist.dto.MyWaitlistResponse;
import com.fairplay.waitlist.dto.WaitlistResponse;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
  @Autowired MyWaitlistService myWaitlistService;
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

  @Test
  @DisplayName("내 WAITING 대기를 취소하면 CANCELLED와 closed_at, 이력 1행을 남기고 자리 수는 바꾸지 않는다")
  void cancelsWaiting() {
    Long slotId = insertFullSlot(1);
    Long waitlistId = waitlistService.register(userId, slotId).waitlistId();

    waitlistService.cancel(userId, waitlistId);

    Map<String, Object> row = waitlistRow(waitlistId);
    assertThat(row.get("status")).isEqualTo("CANCELLED");
    assertThat(row.get("closed_at")).isNotNull();
    assertThat(row.get("offered_at")).isNull();

    List<Map<String, Object>> histories =
        jdbcTemplate.queryForList(
            "SELECT * FROM status_history WHERE target_type = 'WAITLIST' AND target_id = ? "
                + "ORDER BY id",
            waitlistId);
    assertThat(histories).hasSize(2);
    Map<String, Object> history = histories.get(1);
    assertThat(history.get("from_status")).isEqualTo("WAITING");
    assertThat(history.get("to_status")).isEqualTo("CANCELLED");
    assertThat(history.get("reason")).isNull();
    assertThat(history.get("event_id")).isNull();

    assertThat(slotCounters(slotId)).containsExactly(0, 0);
  }

  @Test
  @DisplayName("closed_at은 DB 시각으로 남긴다")
  void cancelsWithDbTime() {
    Long waitlistId = insertWaitlist(userId, insertFullSlot(1), "WAITING");

    waitlistService.cancel(userId, waitlistId);

    Integer secondsFromDbNow =
        jdbcTemplate.queryForObject(
            "SELECT ABS(TIMESTAMPDIFF(SECOND, closed_at, NOW(6))) FROM waitlist WHERE id = ?",
            Integer.class,
            waitlistId);
    assertThat(secondsFromDbNow).isLessThanOrEqualTo(5);
  }

  @ParameterizedTest
  @ValueSource(strings = {"OFFERED", "ASSIGNED", "OFFER_EXPIRED", "SKIPPED_LIMIT", "CANCELLED"})
  @DisplayName("내 대기가 WAITING이 아니면 INVALID_STATE이고 상태·이력을 바꾸지 않는다")
  void rejectsCancelUnlessWaiting(String status) {
    Long slotId = status.equals("OFFERED") ? insertSlot(1, 1, 0, 0) : insertFullSlot(1);
    Long waitlistId =
        status.equals("OFFERED")
            ? insertOffered(userId, slotId)
            : insertWaitlist(userId, slotId, status);

    assertCancelRejected(userId, waitlistId, ErrorCode.INVALID_STATE);
  }

  @ParameterizedTest
  @ValueSource(strings = {"WAITING", "CANCELLED"})
  @DisplayName("남의 대기면 상태와 상관없이 FORBIDDEN이고 상태·이력을 바꾸지 않는다")
  void rejectsCancelOfOthers(String status) {
    Long waitlistId = insertWaitlist(insertUser(), insertFullSlot(1), status);

    assertCancelRejected(userId, waitlistId, ErrorCode.FORBIDDEN);
  }

  @Test
  @DisplayName("없는 대기면 NOT_FOUND다")
  void rejectsCancelOfUnknown() {
    Long waitlistId = insertWaitlist(userId, insertFullSlot(1), "WAITING");

    assertCancelRejected(userId, waitlistId + 1000, ErrorCode.NOT_FOUND);
    assertThat(waitlistRow(waitlistId).get("status")).isEqualTo("WAITING");
  }

  @Test
  @DisplayName("같은 대기를 두 번 취소하면 두 번째는 INVALID_STATE이고 취소 이력은 1행이다")
  void rejectsSecondCancel() {
    Long waitlistId = insertWaitlist(userId, insertFullSlot(1), "WAITING");
    waitlistService.cancel(userId, waitlistId);

    assertCancelRejected(userId, waitlistId, ErrorCode.INVALID_STATE);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("1순위가 취소하면 뒤 순번이 하나씩 당겨지고, 다시 등록하면 맨 뒤 순번을 받는다")
  void pullsRanksForwardAfterFirstCancels() {
    Long slotId = insertFullSlot(1);
    Long a = userId;
    Long b = insertUser();
    Long c = insertUser();
    Long aWaitlistId = waitlistService.register(a, slotId).waitlistId();
    waitlistService.register(b, slotId);
    waitlistService.register(c, slotId);

    waitlistService.cancel(a, aWaitlistId);

    assertThat(myWaitlistService.getMyWaitlists(a).items()).isEmpty();
    assertRank(b, 1, 0);
    assertRank(c, 2, 1);

    WaitlistResponse again = waitlistService.register(a, slotId);
    assertThat(again.waitlistId()).isNotEqualTo(aWaitlistId);
    assertThat(again.rank()).isEqualTo(3);
    assertThat(again.ahead()).isEqualTo(2);
    assertRank(a, 3, 2);
    assertRank(b, 1, 0);
    assertRank(c, 2, 1);
  }

  @Test
  @DisplayName("가운데 순번이 취소하면 그 뒤만 당겨진다")
  void pullsOnlyLaterRanksAfterMiddleCancels() {
    Long slotId = insertFullSlot(1);
    Long a = userId;
    Long b = insertUser();
    Long c = insertUser();
    waitlistService.register(a, slotId);
    Long bWaitlistId = waitlistService.register(b, slotId).waitlistId();
    waitlistService.register(c, slotId);
    assertRank(c, 3, 2);

    waitlistService.cancel(b, bWaitlistId);

    assertRank(a, 1, 0);
    assertRank(c, 2, 1);
  }

  @Test
  @DisplayName("내 대기 목록은 OFFERED가 맨 위이고 WAITING은 등록순이며, 해당 없는 필드는 null이다")
  void listsOfferedFirstThenWaitingInRegistrationOrder() {
    Long laterSlotId = insertFullSlot(1);
    Long earlierSlotId = insertFullSlot(2);
    Long offeredSlotId = insertSlot(3, 1, 0, 0);
    Long laterId = insertWaitlist(userId, laterSlotId, "WAITING");
    Long earlierId = insertWaitlist(userId, earlierSlotId, "WAITING");
    Long offeredId = insertOffered(userId, offeredSlotId);
    // id 순서와 등록 시각 순서를 반대로 둔다.
    setCreatedAt(laterId, "2026-12-01 10:00:02");
    setCreatedAt(earlierId, "2026-12-01 10:00:01");
    setCreatedAt(offeredId, "2026-12-01 10:00:03");
    Long reservationId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM reservation WHERE waitlist_id = ?", Long.class, offeredId);

    MyWaitlistListResponse response = myWaitlistService.getMyWaitlists(userId);

    assertThat(response.activeCount()).isEqualTo(3);
    assertThat(response.limit()).isEqualTo(3);
    assertThat(response.items())
        .extracting(MyWaitlistResponse::waitlistId)
        .containsExactly(offeredId, earlierId, laterId);

    MyWaitlistResponse offered = response.items().get(0);
    assertThat(offered.status()).isEqualTo(WaitlistStatus.OFFERED);
    assertThat(offered.reservationId()).isEqualTo(reservationId);
    assertThat(offered.expiresAt()).isNotNull();
    assertThat(offered.rank()).isNull();
    assertThat(offered.ahead()).isNull();
    assertThat(offered.slot().slotId()).isEqualTo(offeredSlotId);

    MyWaitlistResponse waiting = response.items().get(1);
    assertThat(waiting.status()).isEqualTo(WaitlistStatus.WAITING);
    assertThat(waiting.reservationId()).isNull();
    assertThat(waiting.expiresAt()).isNull();
    assertThat(waiting.rank()).isEqualTo(1);
    assertThat(waiting.ahead()).isZero();
    assertThat(waiting.slot().slotId()).isEqualTo(earlierSlotId);
  }

  @Test
  @DisplayName("OFFERED가 여러 건이면 결제 기한이 가까운 순, 같으면 id 순이다")
  void ordersOfferedByExpiresAt() {
    Long first = insertOffered(userId, insertSlot(1, 1, 0, 0));
    Long second = insertOffered(userId, insertSlot(2, 1, 0, 0));
    Long third = insertOffered(userId, insertSlot(3, 1, 0, 0));
    setExpiresAt(first, "NOW(6) + INTERVAL 9 MINUTE");
    setExpiresAt(second, "NOW(6) + INTERVAL 5 MINUTE");
    LocalDateTime firstExpiresAt =
        jdbcTemplate.queryForObject(
            "SELECT expires_at FROM reservation WHERE waitlist_id = ?", LocalDateTime.class, first);
    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = ? WHERE waitlist_id = ?", firstExpiresAt, third);

    assertThat(myWaitlistService.getMyWaitlists(userId).items())
        .extracting(MyWaitlistResponse::waitlistId)
        .containsExactly(second, first, third);
  }

  @Test
  @DisplayName("끝난 대기와 남의 대기는 목록과 activeCount에서 빠진다")
  void excludesClosedAndOthersFromList() {
    Long slotId = insertFullSlot(1);
    for (String closed : List.of("ASSIGNED", "OFFER_EXPIRED", "SKIPPED_LIMIT", "CANCELLED")) {
      insertWaitlist(userId, slotId, closed);
    }
    Long mine = insertWaitlist(userId, slotId, "WAITING");
    insertWaitlist(insertUser(), insertFullSlot(2), "WAITING");
    insertOffered(insertUser(), insertSlot(3, 1, 0, 0));

    MyWaitlistListResponse response = myWaitlistService.getMyWaitlists(userId);

    assertThat(response.activeCount()).isEqualTo(1);
    assertThat(response.items()).extracting(MyWaitlistResponse::waitlistId).containsExactly(mine);
  }

  @Test
  @DisplayName("목록의 순번은 같은 슬롯의 WAITING만 세고, 등록 시각이 같으면 id 순이다")
  void ranksOnlyWaitingOfSameSlotWithIdTieBreak() {
    Long slotId = insertSlot(1, 1, 0, 0);
    insertOffered(insertUser(), slotId);
    insertWaitlist(insertUser(), slotId, "CANCELLED");
    insertWaitlist(insertUser(), insertFullSlot(2), "WAITING");
    Long tiedBefore = insertWaitlist(insertUser(), slotId, "WAITING");
    Long mine = insertWaitlist(userId, slotId, "WAITING");
    Long tiedAfter = insertWaitlist(insertUser(), slotId, "WAITING");
    // 같은 슬롯의 대기를 모두 같은 시각으로 맞춘다.
    jdbcTemplate.update(
        "UPDATE waitlist SET created_at = '2026-12-01 10:00:00.000001' WHERE slot_id = ?", slotId);

    assertRank(userId, 2, 1);
    assertThat(tiedBefore).isLessThan(mine);
    assertThat(tiedAfter).isGreaterThan(mine);
  }

  @Test
  @DisplayName("목록의 slot은 시설·코트·일시·가격을 주고 시각에 +09:00을 붙인다")
  void mapsSlotFields() {
    Long slotId = insertFullSlot(1);
    insertWaitlist(userId, slotId, "WAITING");
    List<LocalDateTime> slotTimes =
        jdbcTemplate.queryForObject(
            "SELECT start_at, end_at FROM slot WHERE id = ?",
            (rs, rowNum) ->
                List.of(
                    rs.getObject("start_at", LocalDateTime.class),
                    rs.getObject("end_at", LocalDateTime.class)),
            slotId);
    Long facilityId = jdbcTemplate.queryForObject("SELECT id FROM facility", Long.class);

    ReservationSlotResponse slot = myWaitlistService.getMyWaitlists(userId).items().get(0).slot();

    assertThat(slot.slotId()).isEqualTo(slotId);
    assertThat(slot.facilityId()).isEqualTo(facilityId);
    assertThat(slot.facilityName()).isEqualTo("테스트 시설");
    assertThat(slot.spaceName()).isEqualTo("테니스장1");
    assertThat(slot.price()).isEqualTo(6000);
    assertThat(slot.startAt().getOffset()).isEqualTo(ZoneOffset.ofHours(9));
    assertThat(slot.endAt().getOffset()).isEqualTo(ZoneOffset.ofHours(9));
    assertThat(slot.startAt().toLocalDateTime()).isEqualTo(slotTimes.get(0));
    assertThat(slot.endAt().toLocalDateTime()).isEqualTo(slotTimes.get(1));
  }

  @Test
  @DisplayName("활성 대기가 없으면 빈 목록과 activeCount 0, limit 3이다")
  void returnsEmptyList() {
    MyWaitlistListResponse response = myWaitlistService.getMyWaitlists(userId);

    assertThat(response.activeCount()).isZero();
    assertThat(response.limit()).isEqualTo(3);
    assertThat(response.items()).isEmpty();
  }

  /** 거절되면 대기 행과 이력이 그대로여야 한다. */
  private void assertCancelRejected(Long requesterId, Long waitlistId, ErrorCode expected) {
    List<Map<String, Object>> waitlistsBefore =
        jdbcTemplate.queryForList("SELECT * FROM waitlist ORDER BY id");
    int historiesBefore = count("status_history");

    assertThatThrownBy(() -> waitlistService.cancel(requesterId, waitlistId))
        .isInstanceOfSatisfying(
            BusinessException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));

    assertThat(jdbcTemplate.queryForList("SELECT * FROM waitlist ORDER BY id"))
        .isEqualTo(waitlistsBefore);
    assertThat(count("status_history")).isEqualTo(historiesBefore);
  }

  /** 내 대기 목록에서 WAITING 1건의 순번. */
  private void assertRank(Long ownerId, int rank, int ahead) {
    List<MyWaitlistResponse> items = myWaitlistService.getMyWaitlists(ownerId).items();
    assertThat(items).hasSize(1);
    assertThat(items.get(0).rank()).isEqualTo(rank);
    assertThat(items.get(0).ahead()).isEqualTo(ahead);
  }

  private Map<String, Object> waitlistRow(Long waitlistId) {
    return jdbcTemplate.queryForMap("SELECT * FROM waitlist WHERE id = ?", waitlistId);
  }

  private void setCreatedAt(Long waitlistId, String createdAt) {
    jdbcTemplate.update("UPDATE waitlist SET created_at = ? WHERE id = ?", createdAt, waitlistId);
  }

  private void setExpiresAt(Long waitlistId, String expression) {
    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = %s WHERE waitlist_id = ?".formatted(expression),
        waitlistId);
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

  /** 배정된 대기와 그 승계 임시 예약. 대기 id를 돌려준다. */
  private Long insertOffered(Long offeredUserId, Long slotId) {
    Long waitlistId = insertWaitlist(offeredUserId, slotId, "OFFERED");
    jdbcTemplate.update(
        "INSERT INTO reservation "
            + "(reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) + INTERVAL 10 MINUTE, 'HELD')",
        "FP-TEST-" + ++sequence,
        offeredUserId,
        slotId,
        waitlistId);
    return waitlistId;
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
