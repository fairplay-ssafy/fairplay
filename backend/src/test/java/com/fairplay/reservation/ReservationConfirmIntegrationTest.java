package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.ReservationResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * POST /api/reservations/{id}/confirm의 서비스 동작 (docs/api-spec.md 5번 무료 승계 예약 수락, docs/erd.md 상태 흐름). 동시
 * 요청·만료·포기 경합은 따로 동시성 테스트에서 본다.
 *
 * <p>커밋·롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationConfirmIntegrationTest {

  @Autowired ReservationService reservations;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;

  Long user;
  Long otherUser;
  Long slot;
  Long waitlist;
  Long reservation;

  @BeforeEach
  void setUp() {
    clean();
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('confirm@example.com','hash','수락',NOW(6))");
    user = jdbc.queryForObject("SELECT MAX(id) FROM users", Long.class);
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('confirm-other@example.com','hash','다른',NOW(6))");
    otherUser = jdbc.queryForObject("SELECT MAX(id) FROM users", Long.class);
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('confirm','시설','중구',37.5,127,'FREE','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'코트',1,'테니스','confirm' FROM facility");
    // 무료 정원 1, 승계 배정으로 내가 HELD로 잡고 있어 remaining 0·pending_assignment 0
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 10 HOUR,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 12 HOUR,0,1,0 FROM space");
    slot = jdbc.queryForObject("SELECT id FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
        user,
        slot);
    waitlist = jdbc.queryForObject("SELECT id FROM waitlist", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,waitlist_id,expires_at,status) VALUES ('FP-1205-0013',?,?,'SUCCESSION',?,NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        user,
        slot,
        waitlist);
    reservation = jdbc.queryForObject("SELECT id FROM reservation", Long.class);
  }

  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      clean();
    }
  }

  @Test
  @DisplayName("기한 전 무료 승계 HELD를 수락하면 예약 CONFIRMED·대기 ASSIGNED, 이력 2행이고 정원·결제·이벤트·알림은 그대로다")
  void confirmsFreeSuccession() {
    ReservationResponse response = reservations.confirmFreeSuccession(user, reservation);

    assertThat(response.reservationId()).isEqualTo(reservation);
    assertThat(response.reservationNo()).isEqualTo("FP-1205-0013");
    assertThat(response.type()).isEqualTo(ReservationType.SUCCESSION);
    assertThat(response.status()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(response.amount()).isZero();
    // 배정 당시 수락 기한을 기록으로 유지한다
    assertThat(response.expiresAt()).isNotNull();

    assertThat(jdbc.queryForMap("SELECT status,confirmed_at,close_reason FROM reservation"))
        .containsEntry("status", "CONFIRMED")
        .containsEntry("close_reason", null)
        .doesNotContainEntry("confirmed_at", null);
    assertThat(jdbc.queryForMap("SELECT status,closed_at FROM waitlist"))
        .containsEntry("status", "ASSIGNED")
        .doesNotContainEntry("closed_at", null);
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(histories())
        .containsExactly(
            List.of("RESERVATION", reservation, "HELD", "CONFIRMED", "", ""),
            List.of("WAITLIST", waitlist, "OFFERED", "ASSIGNED", "", ""));
    for (String table : new String[] {"payment", "outbox", "notification"}) {
      assertThat(count(table)).as(table).isZero();
    }
  }

  @Test
  @DisplayName("이미 수락한 예약을 다시 수락하면 200으로 같은 예약을 주고 상태·이력은 더하지 않는다")
  void secondConfirmReturnsSameReservation() {
    ReservationResponse first = reservations.confirmFreeSuccession(user, reservation);

    ReservationResponse second = reservations.confirmFreeSuccession(user, reservation);

    assertThat(second).isEqualTo(first);
    assertThat(count("status_history")).isEqualTo(2);
    assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
        .isEqualTo("ASSIGNED");
  }

  @Test
  @DisplayName("없는 예약은 404 NOT_FOUND, 남의 예약은 403 FORBIDDEN이고 아무것도 바꾸지 않는다")
  void rejectsMissingAndOthers() {
    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, reservation + 1000), ErrorCode.NOT_FOUND);
    assertErrorCode(
        () -> reservations.confirmFreeSuccession(otherUser, reservation), ErrorCode.FORBIDDEN);

    assertUnchanged();
  }

  @Test
  @DisplayName("남의 예약이면 이미 확정됐어도 403 FORBIDDEN이다")
  void othersConfirmedIsForbidden() {
    reservations.confirmFreeSuccession(user, reservation);

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(otherUser, reservation), ErrorCode.FORBIDDEN);
  }

  @Test
  @DisplayName("유료 승계 예약은 409 INVALID_STATE이고 아무것도 바꾸지 않는다")
  void paidSuccessionIsInvalidState() {
    jdbc.update("UPDATE slot SET price=6000");

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, reservation), ErrorCode.INVALID_STATE);

    assertUnchanged();
  }

  @Test
  @DisplayName("일반 예약은 무료여도 409 INVALID_STATE이고 아무것도 바꾸지 않는다")
  void normalReservationIsInvalidState() {
    // 다른 날의 무료 슬롯에 일반 HELD
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT space_id,start_at+INTERVAL 1 DAY,end_at+INTERVAL 1 DAY,0,1,0 FROM slot WHERE id=?",
        slot);
    Long otherSlot = jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-1206-0001',?,?,'NORMAL',NOW(6)+INTERVAL 10 MINUTE,'HELD')",
        user,
        otherSlot);
    Long normal = jdbc.queryForObject("SELECT MAX(id) FROM reservation", Long.class);

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, normal), ErrorCode.INVALID_STATE);

    assertThat(
            jdbc.queryForObject("SELECT status FROM reservation WHERE id=?", String.class, normal))
        .isEqualTo("HELD");
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("기한이 지난 HELD는 수락하지 않고 409 INVALID_STATE이며 아무것도 바꾸지 않는다(만료 Scheduler가 처리)")
  void pastDueIsInvalidState() {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, reservation), ErrorCode.INVALID_STATE);

    assertUnchanged();
  }

  @Test
  @DisplayName("DB 기한 정각이면 이미 기한이 지난 것으로 보고 409 INVALID_STATE다")
  void deadlineBoundaryIsInvalidState() {
    tx.executeWithoutResult(
        s -> {
          jdbc.execute("SET timestamp=1800000000");
          try {
            jdbc.update("UPDATE reservation SET expires_at=NOW(6)");
            assertErrorCode(
                () -> reservations.confirmFreeSuccession(user, reservation),
                ErrorCode.INVALID_STATE);
          } finally {
            jdbc.execute("SET timestamp=0");
          }
          s.setRollbackOnly();
        });
    assertUnchanged();
  }

  @Test
  @DisplayName("포기한 승계 예약을 수락하면 409 INVALID_STATE이고 포기 결과를 그대로 둔다")
  void abandonedIsInvalidState() {
    reservations.abandon(user, reservation);

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("EXPIRED");
    assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
        .isEqualTo("OFFER_EXPIRED");
    assertThat(count("status_history")).isEqualTo(2);
  }

  @Test
  @DisplayName("연결된 대기가 OFFERED가 아니면 409 INVALID_STATE이고 예약 확정까지 롤백한다")
  void rollsBackWhenWaitlistNotOffered() {
    jdbc.update("UPDATE waitlist SET status='WAITING',offered_at=NULL");

    assertErrorCode(
        () -> reservations.confirmFreeSuccession(user, reservation), ErrorCode.INVALID_STATE);

    assertThat(jdbc.queryForMap("SELECT status,confirmed_at FROM reservation"))
        .containsEntry("status", "HELD")
        .containsEntry("confirmed_at", null);
    assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
        .isEqualTo("WAITING");
    assertThat(count("status_history")).isZero();
  }

  @Test
  @DisplayName("외부 트랜잭션이 롤백되면 수락의 예약·대기·이력이 함께 복구된다")
  void rollsBackAtomically() {
    tx.executeWithoutResult(
        s -> {
          reservations.confirmFreeSuccession(user, reservation);
          s.setRollbackOnly();
        });

    assertUnchanged();
  }

  // --- 준비·확인 ---

  /** 예약 HELD·대기 OFFERED·정원 그대로이고 이력이 없다. */
  void assertUnchanged() {
    assertThat(jdbc.queryForMap("SELECT status,confirmed_at FROM reservation"))
        .containsEntry("status", "HELD")
        .containsEntry("confirmed_at", null);
    assertThat(jdbc.queryForObject("SELECT status FROM waitlist", String.class))
        .isEqualTo("OFFERED");
    assertThat(slotCounters()).containsExactly(0, 0);
    assertThat(count("status_history")).isZero();
  }

  void assertErrorCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
  }

  /** [remaining, pending_assignment] */
  List<Integer> slotCounters() {
    return jdbc.queryForObject(
        "SELECT remaining,pending_assignment FROM slot WHERE id=?",
        (rs, n) -> List.of(rs.getInt(1), rs.getInt(2)),
        slot);
  }

  /** [target_type, target_id, from_status, to_status, reason(없으면 ""), event_id(없으면 "")] */
  List<List<Object>> histories() {
    return jdbc.query(
        "SELECT target_type,target_id,from_status,to_status,reason,event_id FROM status_history ORDER BY id",
        (rs, n) -> {
          List<Object> row = new ArrayList<>();
          row.add(rs.getString(1));
          row.add(rs.getLong(2));
          row.add(rs.getString(3));
          row.add(rs.getString(4));
          row.add(rs.getString(5) == null ? "" : rs.getString(5));
          row.add(rs.getString(6) == null ? "" : rs.getString(6));
          return row;
        });
  }

  int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③. */
  void assertConsistencyQueriesReturnNoRows() {
    assertThat(
            jdbc.queryForList(
                "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1"))
        .as("② 1인 한도")
        .isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .as("③ 중복 승계")
        .isEmpty();
  }

  void clean() {
    for (String table :
        new String[] {
          "status_history",
          "inbox",
          "outbox",
          "notification",
          "payment",
          "reservation",
          "waitlist",
          "favorite",
          "slot",
          "space",
          "facility",
          "users"
        }) jdbc.update("DELETE FROM " + table);
  }
}
