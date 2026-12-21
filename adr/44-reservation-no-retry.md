# 예약 번호가 충돌하면 INSERT만 JdbcTemplate으로 재시도한다

- 상태: 채택
- 날짜: 2026-12-21
- 이슈: #44

## 배경
예약 번호 `FP-MMDD-NNNN`은 만든 날짜와 난수 4자리라 하루에 1만 개뿐이고, UNIQUE 충돌이 날 수 있어 재시도가 필요하다.
Hibernate는 UNIQUE 위반이 나면 트랜잭션을 롤백 전용으로 표시하므로, 같은 트랜잭션에서 `save()`를 다시 부르는 방법은 쓸 수 없다.

## 검토한 방법
- **INSERT만 `JdbcTemplate`으로 실행하고 새 번호로 재시도**: 한 트랜잭션이 유지되고 `NOW(6)` 기한도 같은 문장에서 계산한다 / JPA와 JDBC가 섞인다
- **트랜잭션 전체를 바깥에서 재시도**: JPA만 쓴다 / `hold`가 두 겹이 되어 본보기 코드로 읽기 어렵다

## 결정과 이유
INSERT만 `JdbcTemplate`으로 실행하고, `uk_reservation_no` 충돌이면 새 번호로 재시도한다.
한 트랜잭션을 유지하면서 `hold` 코드를 읽기 쉽게 하기 위해서다.

## 감수하는 점
- 예약 INSERT만 JDBC를 쓰므로 JPA와 JDBC가 한 서비스에 섞인다.
- `reservation`에 컬럼이 추가되면 엔티티와 INSERT 문을 함께 고쳐야 한다.
