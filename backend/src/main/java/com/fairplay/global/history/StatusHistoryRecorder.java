package com.fairplay.global.history;

import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.global.history.domain.StatusHistory;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상태 전이 이력을 status_history에 남긴다.
 *
 * <p>이력은 상태 변경과 같은 트랜잭션에서 남아야 한다 (상태 변경이 롤백되면 이력도 없어야 한다). 그래서 MANDATORY로 호출 쪽
 * 트랜잭션에 참여만 하고, 트랜잭션 없이 부르면 IllegalTransactionStateException으로 실패한다. 별도 트랜잭션(REQUIRES_NEW)을
 * 열지 않는다.
 *
 * <p>잘못된 인자는 프로그래밍 오류라서 BusinessException이 아니라 표준 예외(NPE·IllegalArgumentException)로 던진다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StatusHistoryRecorder {

  static final int STATUS_MAX_LENGTH = 20;
  static final int REASON_MAX_LENGTH = 30;
  static final int EVENT_ID_MAX_LENGTH = 36;

  private final StatusHistoryRepository statusHistoryRepository;

  /** 사용자·스케줄러가 일으킨 전이. from이 null이면 생성 전이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      HistoryTargetType targetType, Long targetId, Enum<?> from, Enum<?> to, String reason) {
    record(targetType, targetId, from, to, reason, null);
  }

  /** 이벤트 처리 중 일어난 전이. eventId는 원인 이벤트의 UUID 문자열이다. from이 null이면 생성 전이다. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      HistoryTargetType targetType,
      Long targetId,
      Enum<?> from,
      Enum<?> to,
      String reason,
      String eventId) {
    Objects.requireNonNull(targetType, "targetType");
    Objects.requireNonNull(targetId, "targetId");
    Objects.requireNonNull(to, "to");
    String fromStatus = from == null ? null : from.name();
    String toStatus = to.name();
    checkLength("from", fromStatus, STATUS_MAX_LENGTH);
    checkLength("to", toStatus, STATUS_MAX_LENGTH);
    checkLength("reason", reason, REASON_MAX_LENGTH);
    checkLength("eventId", eventId, EVENT_ID_MAX_LENGTH);

    StatusHistory saved =
        statusHistoryRepository.save(
            StatusHistory.builder()
                .targetType(targetType)
                .targetId(targetId)
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                .reason(reason)
                .eventId(eventId)
                .build());
    log.debug(
        "status history recorded historyId={} targetType={} targetId={} from={} to={} reason={} eventId={}",
        saved.getId(),
        targetType,
        targetId,
        fromStatus,
        toStatus,
        reason,
        eventId);
  }

  private static void checkLength(String name, String value, int max) {
    if (value != null && value.length() > max) {
      throw new IllegalArgumentException(
          name + " length must be <= " + max + " but was " + value.length());
    }
  }
}
