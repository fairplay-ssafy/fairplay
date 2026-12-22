# backend — AI 작업 가이드

루트 `AGENTS.md`의 규칙에 더해 아래를 따른다.

## 패키지

```
com.fairplay
├── global/        config, error(ErrorCode·BusinessException·GlobalExceptionHandler),
│                  response(ApiResponse), common(BaseEntity), time
├── user/  facility/  slot/  reservation/  waitlist/  payment/  notification/  favorite/
├── event/         outbox, inbox, OutboxPoller, consumer, 이벤트 payload
└── metric/        행동 로그, 지표·장애 주입 API (test/demo profile)

reservation/                         ← 도메인 하나의 모양
├── ReservationController.java
├── ReservationService.java
├── ReservationRepository.java
├── domain/  Reservation.java, ReservationStatus.java
└── dto/     CreateReservationRequest.java, ReservationResponse.java
```

- 다른 도메인의 Repository를 직접 부르지 않고 그 도메인의 Service를 부른다. 승계처럼 한 트랜잭션에서 여러 테이블을 바꿔야 하면 처리하는 Service 한 곳에 모으고 주석으로 이유를 남긴다.

## 이름

| 대상 | 규칙 | 예 |
| --- | --- | --- |
| 요청 DTO | `{동사}{대상}Request` (record) | `CreateReservationRequest` |
| 응답 DTO | `{대상}Response`, 목록은 `{대상}ListResponse` (record) | `ReservationResponse` |
| 조회 메서드 | `get`(없으면 예외) · `find`(Optional) | `getReservation`, `findActiveHold` |
| 조건부 UPDATE | 바꾸는 내용을 동사로 | `decreaseRemaining`, `confirmIfHeld` |
| 상태 enum | `docs/schema.sql` CHECK 값과 글자까지 같게 | `HELD`, `CONFIRMED` |
| JSON 필드 | 컬럼 이름의 camelCase | `pending_assignment` → `pendingAssignment` |

## 코드 규칙

- 엔티티는 `BaseEntity`(id, createdAt, updatedAt)를 상속하고, `status`는 엔티티마다 enum으로 선언한다 (`@Enumerated(EnumType.STRING)`).
- 엔티티에 setter를 두지 않는다. 상태는 `confirm()`, `expire()` 같은 메서드로 바꾸되, **경합이 있는 전이는 메서드가 아니라 조건부 UPDATE로** 한다.
- Lombok은 `@Getter`, `@RequiredArgsConstructor`, `@NoArgsConstructor(access = AccessLevel.PROTECTED)`, `@Builder`만. `@Data`, `@Setter` 금지
- `@Transactional`은 Service에만, 조회는 `@Transactional(readOnly = true)`. 컨트롤러는 검증·호출·응답 변환만 한다.
- 트랜잭션 안에서 외부 호출(Kafka 발행, HTTP)을 하지 않는다.
- 현재 시각이 필요하면 `Clock` 빈을 주입받는다 (`LocalDateTime.now()` 직접 호출 금지). 기한 비교는 SQL의 `NOW(6)`.
- 스키마 변경은 `src/main/resources/db/migration/V{n}__설명.sql`을 새로 추가한다. `ddl-auto`는 `validate`다.
- 설정값은 `fairplay.*` 프로퍼티로 둔다 (예: `fairplay.hold.minutes`). profile은 `local`, `test`, `demo`.
- 로그는 `log.info("reservation held reservationId={} slotId={}", id, slotId)`처럼 key=value로 남긴다.

## 조건부 UPDATE 예시

```java
@Modifying(clearAutomatically = true)
@Query("UPDATE Slot s SET s.remaining = s.remaining - 1 WHERE s.id = :slotId AND s.remaining > 0")
int decreaseRemaining(@Param("slotId") Long slotId);

// Service
if (slotRepository.decreaseRemaining(slotId) == 0) {
  throw new BusinessException(ErrorCode.SLOT_FULL, new SlotFullData(waitingCount));
}
```

## 테스트

- 조건부 UPDATE, 상태 전이, 승계, 결제-만료 경합을 건드리면 `@Import(TestcontainersConfiguration.class)` 통합 테스트가 필수다. H2를 쓰지 않는다.
- 동시성은 `ExecutorService` + `CountDownLatch`로 같은 슬롯에 동시에 요청하고 "초과 예약 0건"을 확인한다.
- Consumer는 같은 이벤트를 두 번 보내 한 번만 처리되는지 확인한다.
- 정합성 검사 쿼리(`docs/erd.md`)가 0행인지 테스트 끝에서 확인한다.
- 새 `@SpringBootTest` 통합 테스트에서는 spring-security-test의 `csrf()`를 쓰지 않는다. `csrf()`는 Spring 컨텍스트의 CSRF 저장소를 바꿔 두어, 같은 컨텍스트를 함께 쓰는 다른 테스트(`LoginIntegrationTest`의 XSRF-TOKEN 쿠키 확인)를 실행 순서에 따라 깨뜨린다. 대신 `GET /api/time`으로 받은 `XSRF-TOKEN` 쿠키를 `X-XSRF-TOKEN` 헤더에 넣는다 (`EventLogIntegrationTest`). `@WebMvcTest`는 컨텍스트가 따로라 `csrf()`를 써도 된다.
- 이름은 `{대상}Test` / `{대상}IntegrationTest`, `@DisplayName`에 "조건이면 결과"를 한국어로 쓴다.

## 명령어

```bash
./gradlew spotlessApply   # 포맷 (google-java-format)
./gradlew build           # 컴파일 + spotlessCheck + 테스트 (Docker 필요)
./gradlew bootRun         # local profile, docker compose의 MySQL·Kafka 사용
```

Current user: `@AuthenticationPrincipal LoginUser user`, then `user.userId()`.
