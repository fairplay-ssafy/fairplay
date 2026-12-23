-- 무료 일반 예약은 결제 없이 바로 CONFIRMED로 만들어 결제 기한이 없다 (docs/schema.sql reservation, #177).
-- 모든 HELD는 여전히 기한을 가진다. 만료 Scheduler는 status = 'HELD'만 보므로 NULL인 CONFIRMED는 대상이 아니다.
ALTER TABLE reservation
    MODIFY expires_at DATETIME(6) NULL;                     -- HELD 결제·무료 승계 수락 기한(필수). 무료 일반 즉시 확정은 NULL
