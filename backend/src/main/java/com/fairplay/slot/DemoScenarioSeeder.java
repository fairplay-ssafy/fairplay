package com.fairplay.slot;

import com.fairplay.payment.PaymentService;
import com.fairplay.payment.dto.CreatePaymentRequest;
import com.fairplay.reservation.ReservationService;
import com.fairplay.waitlist.WaitlistService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * demo 시연 시나리오: 신도림테니스장의 다음 평일에 민수 확정 예약 + 대기 3명(1순위 지은), 마감 슬롯(다른 사용자 확정, 대기 없음).
 *
 * <p>예약·결제·대기는 실제 Service를 그대로 부른다. 그 메서드들은 REQUIRED 전파라 여기 트랜잭션 하나에 참여하므로, 중간에 실패하면 전부
 * 롤백되어 다음 기동에서 다시 만든다. 대상 조회는 시연 적재 전용이라 다른 도메인의 테이블을 JDBC로 직접 읽는다.
 */
@Service
@Profile("demo")
public class DemoScenarioSeeder {

  private static final Logger log = LoggerFactory.getLogger(DemoScenarioSeeder.class);

  private static final String FACILITY_NAME = "신도림테니스장";
  private static final String FACILITY_AREA = "구로구";
  private static final List<String> WAITERS = List.of("jieun", "seoyeon", "junho");

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final ReservationService reservationService;
  private final PaymentService paymentService;
  private final WaitlistService waitlistService;

  public DemoScenarioSeeder(
      JdbcTemplate jdbc,
      Clock clock,
      ReservationService reservationService,
      PaymentService paymentService,
      WaitlistService waitlistService) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.reservationService = reservationService;
    this.paymentService = paymentService;
    this.waitlistService = waitlistService;
  }

  /** 시연 사용자에게 예약·대기 이력이 하나도 없을 때만 만든다. */
  @Transactional
  public void seed(Set<LocalDate> holidays) {
    // 트랜잭션의 첫 쿼리여야 한다. hold()·register()의 1인 한도 검사가 최신 값을 읽고, 잠금 순서(users → slot)가 지켜진다.
    jdbc.queryForList("SELECT id FROM users WHERE is_demo ORDER BY id FOR UPDATE", Long.class);
    if (hasHistory()) {
      log.info("demo scenario skipped reason=demo_history_exists");
      return;
    }
    List<Long> slots = findTargetSlots(holidays);
    if (slots.isEmpty()) {
      log.warn("demo scenario skipped reason=no_open_slot facility={}", FACILITY_NAME);
      return;
    }
    Long waitedSlot = slots.get(0);
    Long fullSlot = slots.get(1);

    confirm(userId("minsu"), waitedSlot);
    for (String waiter : WAITERS) {
      waitlistService.register(userId(waiter), waitedSlot);
    }
    confirm(userId("haneul"), fullSlot);
    log.info("demo scenario created waitedSlotId={} fullSlotId={}", waitedSlot, fullSlot);
  }

  private void confirm(Long userId, Long slotId) {
    Long reservationId = reservationService.hold(userId, slotId).reservation().reservationId();
    paymentService.pay(
        userId, reservationId, new CreatePaymentRequest("APPROVE", UUID.randomUUID().toString()));
  }

  private boolean hasHistory() {
    return jdbc.queryForObject(
            """
            SELECT EXISTS (SELECT 1 FROM reservation r JOIN users u ON u.id = r.user_id
                           WHERE u.is_demo)
                OR EXISTS (SELECT 1 FROM waitlist w JOIN users u ON u.id = w.user_id
                           WHERE u.is_demo)
            """,
            Integer.class)
        == 1;
  }

  /** 가장 가까운 평일의 같은 코트에서 늦은 시간 두 개. 없으면 빈 목록. */
  private List<Long> findTargetSlots(Set<LocalDate> holidays) {
    LocalDate today = LocalDate.now(clock);
    for (int offset = 1; offset < DemoSlotSeeder.DAYS; offset++) {
      LocalDate date = today.plusDays(offset);
      if (DemoSlotSeeder.isWeekendOrHoliday(date, holidays)) {
        continue;
      }
      List<CourtSlot> open =
          jdbc.query(
              """
              SELECT sl.id, sl.space_id FROM slot sl
              JOIN space s ON s.id = sl.space_id
              JOIN facility f ON f.id = s.facility_id
              WHERE f.name = ? AND f.area_name = ? AND sl.slot_date = ?
                AND sl.status = 'ACTIVE' AND sl.start_at > NOW(6) AND sl.price > 0
                AND sl.capacity = 1 AND sl.remaining = 1 AND sl.pending_assignment = 0
              ORDER BY sl.space_id, sl.start_at DESC
              """,
              (row, n) -> new CourtSlot(row.getLong("id"), row.getLong("space_id")),
              FACILITY_NAME,
              FACILITY_AREA,
              date);
      List<Long> pair = new ArrayList<>();
      long court = 0;
      for (CourtSlot slot : open) {
        if (slot.spaceId() != court) {
          court = slot.spaceId();
          pair.clear();
        }
        pair.add(slot.id());
        if (pair.size() == 2) {
          return pair;
        }
      }
    }
    return List.of();
  }

  private Long userId(String name) {
    return jdbc.queryForObject(
        "SELECT id FROM users WHERE email = ?", Long.class, name + "@demo.fairplay");
  }

  private record CourtSlot(long id, long spaceId) {}
}
