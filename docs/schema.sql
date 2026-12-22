-- =====================================================================
-- FairPlay ERD V2 — MySQL 8.0 DDL
-- 기준: 요구사항 명세서 v2.1 (2026-12-07), 단일 앱 · 단일 스키마 구조
-- 공통 컬럼: id, status, created_at, updated_at (모든 테이블)
-- 시간: DATETIME(6), 앱·DB 세션 타임존 Asia/Seoul. 기한 판정은 DB now(6)
-- 상태값: VARCHAR + CHECK (JPA @Enumerated(STRING)과 1:1)
-- 이 파일은 backend/src/main/resources/db/migration/V1__init.sql과 같은 내용이다.
-- =====================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. users — 회원 (이메일 로그인 + 시연 계정)
-- ---------------------------------------------------------------------
CREATE TABLE users (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    email            VARCHAR(255) NOT NULL,
    password_hash    VARCHAR(100) NOT NULL,                 -- 비밀번호 해시 (BCrypt)
    name             VARCHAR(50)  NOT NULL,
    is_demo          BOOLEAN      NOT NULL DEFAULT FALSE,   -- 시연 계정 (demo profile)
    terms_agreed_at  DATETIME(6)  NOT NULL,                 -- [필수] 약관 동의 시각
    notify_opt_in    BOOLEAN      NOT NULL DEFAULT FALSE,   -- [선택] 빈자리·승계 알림 수신 동의
    status           VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_email (email),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'WITHDRAWN'))
) ENGINE = InnoDB COMMENT '회원. 1인 한도·대기 3건 검사 때 이 행을 SELECT … FOR UPDATE로 잠금';

-- ---------------------------------------------------------------------
-- 2. facility — 시설. 서울시 공공서비스예약 데이터의 장소명 + 좌표가 같으면 한 시설로 묶음
-- ---------------------------------------------------------------------
CREATE TABLE facility (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    source_key        VARCHAR(150)  NOT NULL,               -- 장소명|위도|경도 (소수 4자리). 초기 데이터를 다시 넣어도 같은 시설로 인식
    name              VARCHAR(100)  NOT NULL,               -- 시설 이름 (원본 장소명 PLACENM)
    area_name         VARCHAR(20)   NOT NULL,               -- 자치구 (원본 AREANM). 상세 주소가 없어 "구 + 시설명"으로 표시
    lat               DECIMAL(10,7) NOT NULL,               -- 위도 (원본 Y)
    lng               DECIMAL(10,7) NOT NULL,               -- 경도 (원본 X)
    phone             VARCHAR(30)   NULL,                   -- 전화번호 (원본 TELNO)
    image_path        VARCHAR(255)  NULL,                   -- 미리 받아 둔 대표 사진 경로 (원본 사진 주소는 직접 연결하지 않음)
    pay_type          VARCHAR(10)   NOT NULL,               -- 유료 PAID | 무료 FREE (원본 PAYATNM)
    target_info       VARCHAR(100)  NULL,                   -- 이용 대상 (원본 USETGTINFO)
    open_time         TIME          NULL,                   -- 화면 표시용 운영 시작 시각 (공간들 중 가장 이른 시각)
    close_time        TIME          NULL,                   -- 화면 표시용 운영 종료 시각 (공간들 중 가장 늦은 시각)
    info_json         JSON          NULL,                   -- 상세 안내문에서 뽑은 정보 (요금표·계절별 운영 시간·시설 현황·예약 오픈 등)
    notice_text       MEDIUMTEXT    NULL,                   -- 상세 안내문 원문 (원본 DTLCONT, 태그 제거). AI 이용 규정 답변의 근거 문서
    source_url        VARCHAR(500)  NULL,                   -- 서울시 예약 페이지 주소 ("원문 보기" 링크)
    source_updated_at DATE          NOT NULL,               -- 데이터 기준일 ("정보 출처 · 기준일")
    status            VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    created_at        DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_facility_source_key (source_key),
    KEY idx_facility_area (area_name),
    CONSTRAINT ck_facility_pay_type CHECK (pay_type IN ('PAID', 'FREE')),
    CONSTRAINT ck_facility_status   CHECK (status IN ('ACTIVE', 'HIDDEN'))
) ENGINE = InnoDB COMMENT '시설. 주소·면적·수용 인원은 원본 데이터에 없어 컬럼을 두지 않음 (화면에서 해당 줄을 숨김)';

-- ---------------------------------------------------------------------
-- 3. space — 예약 공간 (코트·구장 등). 원본 데이터는 같은 공간이 평일용·주말용 2줄로 나뉘어 있어 1개로 합침
-- ---------------------------------------------------------------------
CREATE TABLE space (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    facility_id     BIGINT      NOT NULL,
    name            VARCHAR(50) NOT NULL,                   -- 공간 이름 (예: 테니스장1, 원본 서비스명에서 추출)
    space_no        INT         NOT NULL,                   -- 시설 안 공간 번호 1, 2, … (화면의 코트 선택 칩 순서)
    sport           VARCHAR(30) NOT NULL,                   -- 종목 (예: 테니스장, 원본 MINCLASSNM). 종목 칩·검색 필터에 사용
    weekday_svc_id  VARCHAR(30) NULL,                       -- 원본 평일 서비스 ID (SVCID)
    weekend_svc_id  VARCHAR(30) NULL,                       -- 원본 주말·공휴일 서비스 ID (SVCID)
    status          VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_space_facility_no (facility_id, space_no),
    UNIQUE KEY uk_space_weekday_svc (weekday_svc_id),
    UNIQUE KEY uk_space_weekend_svc (weekend_svc_id),
    KEY idx_space_sport (sport),
    CONSTRAINT fk_space_facility FOREIGN KEY (facility_id) REFERENCES facility (id),
    CONSTRAINT ck_space_svc      CHECK (weekday_svc_id IS NOT NULL OR weekend_svc_id IS NOT NULL),
    CONSTRAINT ck_space_status   CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB COMMENT '예약 공간(코트·구장 등). 종목은 시설이 아니라 공간에 둠 (한 장소에 종목이 여러 개일 수 있음)';

-- ---------------------------------------------------------------------
-- 4. slot — 예약 단위 (공간 × 2시간). 정원 기반 카운터
--    항상 성립해야 하는 식: 정원 = 남은 자리 + 승계 대기 자리 + 진행 중 예약(HELD·CONFIRMED) 수
-- ---------------------------------------------------------------------
CREATE TABLE slot (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    space_id            BIGINT      NOT NULL,
    start_at            DATETIME(6) NOT NULL,
    end_at              DATETIME(6) NOT NULL,
    slot_date           DATE AS (DATE(start_at)) STORED,   -- 1인 한도 "같은 날" 판정, 날짜별 조회
    price               INT         NOT NULL,               -- 결제 금액 (안내문의 1시간 요금 × 2시간, 평일·주말 요금 따로)
    capacity            INT         NOT NULL DEFAULT 1,     -- 공간 통째로 빌리므로 기본 1. 동시성 부하 테스트용 슬롯만 10
    remaining           INT         NOT NULL,               -- 바로 예약 가능한 자리
    pending_assignment  INT         NOT NULL DEFAULT 0,     -- 취소분 중 승계 처리 대기 중인 자리
    status              VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_slot_space_start (space_id, start_at),
    KEY idx_slot_date (slot_date),
    CONSTRAINT fk_slot_space        FOREIGN KEY (space_id) REFERENCES space (id),
    CONSTRAINT ck_slot_time         CHECK (end_at > start_at),
    CONSTRAINT ck_slot_price        CHECK (price >= 0),
    CONSTRAINT ck_slot_capacity     CHECK (capacity >= 1),
    CONSTRAINT ck_slot_counters     CHECK (remaining >= 0 AND pending_assignment >= 0
                                           AND remaining + pending_assignment <= capacity),
    CONSTRAINT ck_slot_status       CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB COMMENT '슬롯. "예약 가능/마감"은 status가 아니라 remaining으로 판단. status는 운영 중단 여부';

-- ---------------------------------------------------------------------
-- 5. waitlist — 대기. 순번은 저장하지 않고 (created_at, id) 순서로 조회 시 계산
-- ---------------------------------------------------------------------
CREATE TABLE waitlist (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    user_id      BIGINT      NOT NULL,
    slot_id      BIGINT      NOT NULL,
    offered_at   DATETIME(6) NULL,
    closed_at    DATETIME(6) NULL,                          -- ASSIGNED·OFFER_EXPIRED·SKIPPED_LIMIT·CANCELLED 시각
    active_flag  TINYINT AS (IF(status IN ('WAITING', 'OFFERED'), 1, NULL)) STORED,
    status       VARCHAR(20) NOT NULL DEFAULT 'WAITING',
    created_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),  -- 순번 기준 시각
    updated_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_waitlist_active (user_id, slot_id, active_flag),   -- 같은 슬롯 활성 대기 1건 (끝난 뒤 재등록 허용)
    KEY idx_waitlist_queue (slot_id, status, created_at, id),         -- 1순위 찾기 · 순번 계산
    KEY idx_waitlist_user (user_id, status),
    CONSTRAINT fk_waitlist_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_waitlist_slot FOREIGN KEY (slot_id) REFERENCES slot (id),
    CONSTRAINT ck_waitlist_status CHECK (status IN
        ('WAITING', 'OFFERED', 'ASSIGNED', 'OFFER_EXPIRED', 'SKIPPED_LIMIT', 'CANCELLED'))
) ENGINE = InnoDB COMMENT '대기. 전체 활성 대기 3건 제한은 users 행 잠금 후 앱에서 검사';

-- ---------------------------------------------------------------------
-- 6. reservation — 예약 (NORMAL = 선착순, SUCCESSION = 대기 승계)
-- ---------------------------------------------------------------------
CREATE TABLE reservation (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    reservation_no  VARCHAR(20) NOT NULL,                   -- FP-MMDD-NNNN (화면 표시용)
    user_id         BIGINT      NOT NULL,
    slot_id         BIGINT      NOT NULL,
    type            VARCHAR(20) NOT NULL,
    waitlist_id     BIGINT      NULL,                       -- SUCCESSION일 때 원래 대기
    expires_at      DATETIME(6) NULL,                       -- HELD 결제·무료 승계 수락 기한(필수). 무료 일반 즉시 확정은 NULL
    confirmed_at    DATETIME(6) NULL,
    closed_at       DATETIME(6) NULL,                       -- CANCELLED·EXPIRED 시각
    close_reason    VARCHAR(20) NULL,                       -- USER_CANCEL | TIMEOUT | ABANDONED
    active_flag     TINYINT AS (IF(status IN ('HELD', 'CONFIRMED'), 1, NULL)) STORED,
    status          VARCHAR(20) NOT NULL DEFAULT 'HELD',
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_reservation_no (reservation_no),
    UNIQUE KEY uk_reservation_active (user_id, slot_id, active_flag), -- 중복 클릭 멱등 (같은 슬롯 활성 예약 1건)
    UNIQUE KEY uk_reservation_waitlist (waitlist_id),                 -- 대기 1건당 승계 예약 1건
    KEY idx_reservation_expiry (status, expires_at),                  -- 만료 Scheduler
    KEY idx_reservation_user (user_id, status),
    KEY idx_reservation_slot (slot_id, status),
    CONSTRAINT fk_reservation_user     FOREIGN KEY (user_id)     REFERENCES users (id),
    CONSTRAINT fk_reservation_slot     FOREIGN KEY (slot_id)     REFERENCES slot (id),
    CONSTRAINT fk_reservation_waitlist FOREIGN KEY (waitlist_id) REFERENCES waitlist (id),
    CONSTRAINT ck_reservation_type     CHECK (type IN ('NORMAL', 'SUCCESSION')),
    CONSTRAINT ck_reservation_succ     CHECK ((type = 'SUCCESSION') = (waitlist_id IS NOT NULL)),
    CONSTRAINT ck_reservation_reason   CHECK (close_reason IS NULL OR close_reason IN ('USER_CANCEL', 'TIMEOUT', 'ABANDONED')),
    CONSTRAINT ck_reservation_status   CHECK (status IN ('HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED'))
) ENGINE = InnoDB COMMENT '예약. 1인 한도(같은 날 활성 1건)는 컬럼 없이 활성 예약 조회로 판단';

-- ---------------------------------------------------------------------
-- 7. payment — 결제 시도 (예약 1건에 N건). 테스트 PG
-- ---------------------------------------------------------------------
CREATE TABLE payment (
    id               BIGINT      NOT NULL AUTO_INCREMENT,
    reservation_id   BIGINT      NOT NULL,
    idempotency_key  VARCHAR(64) NOT NULL,
    scenario         VARCHAR(10) NOT NULL,                  -- 사용자가 테스트 결제창에서 고른 결과
    amount           INT         NOT NULL,
    pg_respond_at    DATETIME(6) NULL,                      -- DELAY일 때 테스트 PG가 응답할 예정 시각 (재시작해도 유지)
    responded_at     DATETIME(6) NULL,                      -- PG 결과 도착 시각
    refunded_at      DATETIME(6) NULL,
    refund_reason    VARCHAR(30) NULL,                      -- LATE_APPROVAL | RESERVATION_CANCELLED
    pending_flag     TINYINT AS (IF(status = 'PENDING', 1, NULL)) STORED,
    approved_flag    TINYINT AS (IF(status = 'APPROVED', 1, NULL)) STORED,
    status           VARCHAR(20) NOT NULL DEFAULT 'REQUESTED',
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),  -- 요청 시각
    updated_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_payment_idempotency (idempotency_key),
    UNIQUE KEY uk_payment_one_pending  (reservation_id, pending_flag),   -- PENDING 중 새 결제 → PAYMENT_IN_PROGRESS
    UNIQUE KEY uk_payment_one_approved (reservation_id, approved_flag),  -- 예약당 승인 1건
    KEY idx_payment_delay (status, pg_respond_at),                       -- 지연 응답 처리기
    CONSTRAINT fk_payment_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id),
    CONSTRAINT ck_payment_scenario CHECK (scenario IN ('APPROVE', 'FAIL', 'DELAY')),
    CONSTRAINT ck_payment_amount   CHECK (amount >= 0),
    CONSTRAINT ck_payment_reason   CHECK (refund_reason IS NULL OR refund_reason IN ('LATE_APPROVAL', 'RESERVATION_CANCELLED')),
    CONSTRAINT ck_payment_status   CHECK (status IN ('REQUESTED', 'PENDING', 'APPROVED', 'FAILED', 'REFUNDED'))
) ENGINE = InnoDB COMMENT '결제 시도. 모의 환불은 즉시 REFUNDED';

-- ---------------------------------------------------------------------
-- 8. notification — 알림함 (4종). 순번 변경 알림은 만들지 않음
-- ---------------------------------------------------------------------
CREATE TABLE notification (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    type            VARCHAR(20)  NOT NULL,
    reservation_id  BIGINT       NULL,                      -- 딥링크 /pay/{reservationId}
    title           VARCHAR(100) NOT NULL,                  -- 생성 시점 문구를 저장 (이후 데이터가 바뀌어도 기록 유지)
    body            VARCHAR(500) NOT NULL,
    read_at         DATETIME(6)  NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'UNREAD',
    created_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_notification_user_time (user_id, created_at),   -- 목록 · ?after= polling
    KEY idx_notification_user_status (user_id, status),     -- 안 읽음 배지
    CONSTRAINT fk_notification_user        FOREIGN KEY (user_id)        REFERENCES users (id),
    CONSTRAINT fk_notification_reservation FOREIGN KEY (reservation_id) REFERENCES reservation (id),
    CONSTRAINT ck_notification_type   CHECK (type IN ('OFFERED', 'OFFER_EXPIRED', 'HANDED_OVER', 'REFUNDED')),
    CONSTRAINT ck_notification_status CHECK (status IN ('UNREAD', 'READ'))
) ENGINE = InnoDB COMMENT '알림. 원인 처리와 같은 트랜잭션에서 저장';

-- ---------------------------------------------------------------------
-- 9. favorite — 즐겨찾기 (Should). 해제는 status = INACTIVE
-- ---------------------------------------------------------------------
CREATE TABLE favorite (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    user_id      BIGINT      NOT NULL,
    facility_id  BIGINT      NOT NULL,
    status       VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_favorite_user_facility (user_id, facility_id),
    CONSTRAINT fk_favorite_user     FOREIGN KEY (user_id)     REFERENCES users (id),
    CONSTRAINT fk_favorite_facility FOREIGN KEY (facility_id) REFERENCES facility (id),
    CONSTRAINT ck_favorite_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB COMMENT '즐겨찾기. PUT = ACTIVE, DELETE = INACTIVE (행은 유지)';

-- ---------------------------------------------------------------------
-- 10. outbox — Transactional Outbox (ReservationCancelled, OfferExpired)
-- ---------------------------------------------------------------------
CREATE TABLE outbox (
    id             BIGINT      NOT NULL AUTO_INCREMENT,     -- 발행 순서
    event_id       CHAR(36)    NOT NULL,                    -- UUID, Inbox 멱등 키
    event_type     VARCHAR(50) NOT NULL,
    slot_id        BIGINT      NOT NULL,                    -- 메시지 키 (Kafka 파티션 키)
    payload        JSON        NOT NULL,                    -- reservationId, waitlistId 등
    occurred_at    DATETIME(6) NOT NULL,
    published_at   DATETIME(6) NULL,
    attempt_count  INT         NOT NULL DEFAULT 0,
    last_error     VARCHAR(500) NULL,
    status         VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_event (event_id),
    KEY idx_outbox_poll (status, id),                       -- Poller: PENDING을 id순으로
    CONSTRAINT ck_outbox_type   CHECK (event_type IN ('ReservationCancelled', 'OfferExpired')),
    CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED'))
) ENGINE = InnoDB COMMENT 'Outbox. 상태 변경과 같은 트랜잭션에서 저장, Poller가 1초마다 발행';

-- ---------------------------------------------------------------------
-- 11. inbox — 중복 수신 차단. 승계 처리와 같은 트랜잭션에서 insert
-- ---------------------------------------------------------------------
CREATE TABLE inbox (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    consumer_group  VARCHAR(50) NOT NULL,
    event_id        CHAR(36)    NOT NULL,
    event_type      VARCHAR(50) NOT NULL,
    status          VARCHAR(20) NOT NULL DEFAULT 'PROCESSED',
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),  -- 처리 시각
    updated_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_inbox_event (consumer_group, event_id),   -- 중복 키 = 이미 처리한 이벤트
    CONSTRAINT ck_inbox_status CHECK (status IN ('PROCESSED'))
) ENGINE = InnoDB COMMENT 'Inbox. insert 성공 = 처음 받은 이벤트';

-- ---------------------------------------------------------------------
-- 12. status_history — 예약·대기·결제 상태 변경 이력 (재결제 성공률·승계 지표 계산에 사용)
-- ---------------------------------------------------------------------
CREATE TABLE status_history (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    target_type  VARCHAR(20) NOT NULL,
    target_id    BIGINT      NOT NULL,
    from_status  VARCHAR(20) NULL,                          -- 생성이면 NULL
    to_status    VARCHAR(20) NOT NULL,
    reason       VARCHAR(30) NULL,                          -- TIMEOUT, ABANDONED, LATE_APPROVAL, WAITLIST_EXHAUSTED …
    event_id     CHAR(36)    NULL,                          -- 이벤트로 일어난 전이면 원인 이벤트
    status       VARCHAR(20) NOT NULL DEFAULT 'RECORDED',
    created_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),  -- 전이 시각
    updated_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_history_target (target_type, target_id, id),
    KEY idx_history_time (created_at),
    CONSTRAINT ck_history_target CHECK (target_type IN ('RESERVATION', 'WAITLIST', 'PAYMENT', 'SLOT')),
    CONSTRAINT ck_history_status CHECK (status IN ('RECORDED'))
) ENGINE = InnoDB COMMENT '상태 이력. 상태 변경과 같은 트랜잭션에서 저장. 대상 테이블이 여러 개라 FK 없음';

-- ---------------------------------------------------------------------
-- 13. event_log — 행동 로그 (앱 + 랜딩). 로그인 전 행동은 user_id NULL
-- ---------------------------------------------------------------------
CREATE TABLE event_log (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    user_id     BIGINT      NULL,
    session_id  VARCHAR(64) NOT NULL,                       -- 사용성 테스트 세션 / 랜딩 방문 세션
    name        VARCHAR(50) NOT NULL,                       -- reserve_click, hero_cta_click …
    props       JSON        NULL,                           -- slotId, UTM, 헤드라인 A/B 등
    status      VARCHAR(20) NOT NULL DEFAULT 'RECORDED',
    created_at  DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_event_name_time (name, created_at),
    KEY idx_event_session (session_id),
    CONSTRAINT fk_event_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_event_status CHECK (status IN ('RECORDED'))
) ENGINE = InnoDB COMMENT '행동 로그';

-- ---------------------------------------------------------------------
-- 14. landing_signup — 수요 검증 랜딩페이지 사전 등록
-- ---------------------------------------------------------------------
CREATE TABLE landing_signup (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    email             VARCHAR(255) NOT NULL,
    segment           VARCHAR(10)  NOT NULL,                -- hold | waitlist | both
    sport             VARCHAR(30)  NULL,
    usability_opt_in  BOOLEAN      NOT NULL DEFAULT FALSE,  -- 사용성 테스트 참여
    headline_variant  CHAR(1)      NOT NULL,                -- 노출된 Hero 헤드라인 A | B
    utm_source        VARCHAR(100) NULL,
    utm_medium        VARCHAR(100) NULL,
    utm_campaign      VARCHAR(100) NULL,
    status            VARCHAR(20)  NOT NULL DEFAULT 'SUBSCRIBED',
    created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_landing_email (email),
    CONSTRAINT ck_landing_segment CHECK (segment IN ('hold', 'waitlist', 'both')),
    CONSTRAINT ck_landing_variant CHECK (headline_variant IN ('A', 'B')),
    CONSTRAINT ck_landing_status  CHECK (status IN ('SUBSCRIBED', 'DELETED'))
) ENGINE = InnoDB COMMENT '랜딩 사전 등록. 공개 조회 경로 없음, 테스트 종료 후 삭제';
