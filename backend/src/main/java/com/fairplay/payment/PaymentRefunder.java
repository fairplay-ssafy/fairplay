package com.fairplay.payment;

import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 확정 예약 취소의 모의 환불. 승인된 결제를 즉시 REFUNDED로 바꾼다.
 *
 * <p>결제 엔티티·Repository는 테스트 결제(#47)에서 만든다. 그 전까지 취소(#58)가 쓰는 두 문장만 JdbcTemplate으로 둔다. 환불은
 * 예약 취소와 같은 트랜잭션에서만 일어나야 해서 MANDATORY로 호출 쪽 트랜잭션에 참여만 한다.
 */
@Component
@RequiredArgsConstructor
public class PaymentRefunder {

  /** payment.refund_reason과 status_history.reason에 남기는 값. */
  public static final String REASON_RESERVATION_CANCELLED = "RESERVATION_CANCELLED";

  // approved_flag로 uk_payment_one_approved의 한 행만 잠근다. status로 찾으면 uk_payment_one_pending의 간격까지 잠가
  // 다른 예약의 결제 생성이 이 트랜잭션이 끝날 때까지 기다린다(#58 실측).
  private static final String SELECT_APPROVED_SQL =
      "SELECT id, amount FROM payment WHERE reservation_id = ? AND approved_flag = 1 FOR UPDATE";

  private static final String REFUND_SQL =
      """
      UPDATE payment SET status = 'REFUNDED', refunded_at = NOW(6), refund_reason = ?
      WHERE id = ? AND status = 'APPROVED'
      """;

  private final JdbcTemplate jdbcTemplate;

  /** 승인 결제. uk_payment_one_approved 때문에 예약당 많아야 1건이다. 환불 전에 그 행을 잠근다. */
  public record ApprovedPayment(Long paymentId, int amount) {}

  /** 이 예약의 APPROVED 결제를 FOR UPDATE로 잠그고 읽는다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<ApprovedPayment> findApproved(Long reservationId) {
    List<ApprovedPayment> rows =
        jdbcTemplate.query(
            SELECT_APPROVED_SQL,
            (rs, rowNum) -> new ApprovedPayment(rs.getLong("id"), rs.getInt("amount")),
            reservationId);
    return rows.stream().findFirst();
  }

  /** APPROVED일 때만 REFUNDED(RESERVATION_CANCELLED)로 바꾼다. 바뀐 행 수를 돌려준다. 시각은 DB NOW(6)이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public int refundIfApproved(Long paymentId) {
    return jdbcTemplate.update(REFUND_SQL, REASON_RESERVATION_CANCELLED, paymentId);
  }
}
