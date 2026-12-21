package com.fairplay.event;

import com.fairplay.event.domain.EventType;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 처리하는 이벤트를 inbox에 남긴다. INSERT에 성공하면 처음 받은 이벤트다.
 *
 * <p>처리와 같은 트랜잭션에서 남아야 하므로 MANDATORY로 참여만 한다.
 *
 * <p>JPA save가 아니라 JdbcTemplate을 쓴다. JPA는 UNIQUE 위반이 나면 트랜잭션을 롤백 전용으로 표시해 "중복이면 처리 없이 커밋"을 할 수
 * 없다. JDBC는 실패한 INSERT 문만 취소된다 (adr/44-reservation-no-retry.md와 같은 이유).
 */
@Component
@RequiredArgsConstructor
class InboxRecorder {

  private static final String INSERT_SQL =
      "INSERT INTO inbox (consumer_group, event_id, event_type) VALUES (?, ?, ?)";

  private final JdbcTemplate jdbcTemplate;

  /**
   * 처음 받은 이벤트면 true, 이미 처리한 이벤트면 false. 다른 트랜잭션이 같은 이벤트를 처리하는 중이면 끝날 때까지 기다린다.
   *
   * <p>중복 예외는 이 메서드 안에서 잡아야 한다. 밖으로 나가면 트랜잭션 프록시가 롤백 전용으로 표시한다. inbox에서 겹칠 수 있는 UNIQUE 키는
   * uk_inbox_event 하나뿐이라(PK는 자동 증가) 제약 이름을 따로 확인하지 않는다. 다른 제약 위반은 그대로 던진다.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean insertIfAbsent(String consumerGroup, UUID eventId, EventType eventType) {
    try {
      jdbcTemplate.update(INSERT_SQL, consumerGroup, eventId.toString(), eventType.name());
      return true;
    } catch (DuplicateKeyException e) {
      return false;
    }
  }
}
