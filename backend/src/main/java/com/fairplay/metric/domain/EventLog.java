package com.fairplay.metric.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 행동 로그 1건 (앱 + 랜딩). 로그인 전 행동은 userId가 null이다. 쌓기만 하고 바꾸지 않는다. */
@Getter
@Entity
@Table(name = "event_log")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EventLog extends BaseEntity {

  @Column(name = "user_id", updatable = false)
  private Long userId;

  @Column(name = "session_id", nullable = false, updatable = false, length = 64)
  private String sessionId;

  @Column(name = "name", nullable = false, updatable = false, length = 50)
  private String name;

  /** 요청의 props 객체를 직렬화한 JSON 문자열. 없으면 null. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "props", updatable = false)
  private String props;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private EventLogStatus status;

  @Builder
  private EventLog(Long userId, String sessionId, String name, String props) {
    this.userId = userId;
    this.sessionId = sessionId;
    this.name = name;
    this.props = props;
    this.status = EventLogStatus.RECORDED;
  }
}
