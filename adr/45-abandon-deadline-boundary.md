# 기한이 지난 HELD 예약은 포기를 받지 않고 INVALID_STATE로 거절한다

- 상태: 초안 (확인 필요)
- 날짜: 2026-12-23
- 이슈: #45

## 배경
만료 Scheduler는 몇 초 간격으로 돌기 때문에, 기한(`expires_at`)이 지났는데 아직 HELD인 예약이 잠깐 있다. 이때 사용자가 포기(`POST /api/reservations/{id}/abandon`)를 누르면 어떻게 할지 정해야 했다. docs/api-spec.md abandon 절에는 "HELD만 포기할 수 있다"만 있고 기한 경계는 없다.

## 검토한 방법
- **INVALID_STATE로 거절 (`expires_at > NOW(6)`일 때만 포기)**: 결제 승인(`confirmIfHeld`)·무료 수락과 같은 경계라 한 행에서 만료와 포기가 겹치지 않는다. close_reason이 사실(TIMEOUT)대로 남고, 승계면 OFFER_EXPIRED 알림 흐름도 그대로다 / 사용자가 잠깐 409를 본다
- **ABANDONED로 받아 줌**: 사용자가 누른 대로 끝난다 / 기한이 지난 예약이 ABANDONED로 남아 지표·알림이 사실과 다르고, 만료 쿼리(`<= NOW(6)`)와 조건이 겹친다
- **TIMEOUT으로 처리**: 결과가 사실과 맞다 / 포기 API가 만료를 대신하게 되어 알림·이력 책임이 섞인다

## 결정과 이유
INVALID_STATE로 거절한다. 다른 상태 전이와 같은 기한 경계를 쓰고, 만료와 포기가 서로 다른 조건(`<= NOW(6)` / `> NOW(6)`)이라 같은 예약이 두 번 복원될 길이 없다. 몇 초 안에 Scheduler가 TIMEOUT으로 정리한다.

이유는 pm 추천안을 따른 것으로, 사용자가 확인하지 않았다(밤사이 추천안으로 진행). 확인 필요.

## 감수하는 점
- 기한 직후 포기를 누른 사용자는 409 INVALID_STATE를 보고, 화면은 다시 조회해 만료 상태를 보여 줘야 한다(#53).
- api-spec abandon 절에 이 경계를 적으려면 docs-change가 필요하다.
