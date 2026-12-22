package com.fairplay.global.common;

import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import java.time.LocalDateTime;
import lombok.Getter;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;

/**
 * 모든 엔티티의 공통 컬럼: id, created_at, updated_at.
 *
 * <p>created_at·updated_at은 DB 기본값(CURRENT_TIMESTAMP(6), ON UPDATE)이 채우고 JPA는 읽기만 한다. status는
 * 테이블마다 값이 달라서 각 엔티티가 자기 enum으로 선언한다 ({@code @Enumerated(EnumType.STRING)}).
 */
@Getter
@MappedSuperclass
public abstract class BaseEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  // DATETIME(6)의 서울 현지 시각을 시간대 변환 없이 읽는다.
  @Generated(event = EventType.INSERT)
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "created_at", insertable = false, updatable = false)
  private LocalDateTime createdAt;

  @Generated(event = {EventType.INSERT, EventType.UPDATE})
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "updated_at", insertable = false, updatable = false)
  private LocalDateTime updatedAt;
}
