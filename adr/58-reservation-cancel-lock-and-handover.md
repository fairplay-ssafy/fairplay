# 확정 취소는 상태와 마감을 한 UPDATE로 판정하고, 넘겨받을 대기는 잠금 읽기로 본다

- 상태: 채택
- 날짜: 2026-12-22
- 이슈: #58

## 배경
확정 예약 취소는 한 트랜잭션에서 예약 취소, 결제 환불, `pending_assignment + 1`, outbox 저장을 한다. 두 가지를 정해야 했다.
- 마감(이용 1시간 전) 판정을 어디서 하는가. 상세 화면의 "취소 가능"과 같은 판정이어야 한다.
- 응답의 `handOver`(WAITLIST/OPEN)를 무엇으로 읽는가. 취소는 users 잠금 뒤 예약을 일반 읽기로 읽어 스냅샷이 그때 고정되고, slot 잠금을 기다리는 사이 다른 사람의 대기 등록이 커밋될 수 있다.

## 검토한 방법
- 마감 판정
  - **조건부 UPDATE의 WHERE에 마감식을 넣음**: 상태와 마감을 한 문장, 한 `NOW(6)`으로 판정한다 / 0행일 때 원인을 앞서 읽은 상태로 골라야 한다
  - **UPDATE 뒤에 마감을 따로 SELECT하고 예외로 롤백**: 읽기 쉽다 / 문장이 둘이라 판정 시각이 둘이 된다
- `handOver` 읽기
  - **대기 유무만 `FOR SHARE` 잠금 읽기**: 최신 커밋 값을 본다 / `idx_waitlist_queue`에 다음 키까지 간격 잠금이 걸린다
  - **일반 SELECT**: 잠금이 없다 / 먼저 커밋된 대기 등록을 놓쳐 OPEN이 나온다(동시성 테스트 C-1로 확인)
  - **예약 행을 `FOR SHARE`로 먼저 읽어 스냅샷을 늦춤**: 간격 잠금이 없다 / 잠금 순서가 users → 예약 → slot이 되어 ADR 63·64와 어긋난다
  - **취소 트랜잭션만 READ COMMITTED**: 간격 잠금이 없다 / 이 레포에서 처음 격리 수준을 바꾸게 된다

## 결정과 이유
- 마감은 조건부 UPDATE의 WHERE에 넣는다. 0행이면 읽은 상태가 CONFIRMED일 때 `CANCEL_DEADLINE_PASSED`, 아니면 `INVALID_STATE`다. 판정 시각이 하나이고, 상세의 `cancellable = CONFIRMED AND 마감 전`과 같은 구조다.
- `handOver`는 대기 유무만 `FOR SHARE`로 읽는다. 잠금 순서(users → slot → 행)를 바꾸지 않고 먼저 커밋된 대기를 놓치지 않는다. 이 잠금 때문에 기다리는 상대(다른 슬롯의 대기 등록)는 그 뒤에 취소가 쥔 잠금을 요청하지 않으므로 교착이 생기지 않는다.
- 환불할 결제는 `approved_flag = 1`로 찾아 `uk_payment_one_approved` 한 행만 잠근다. `status = 'APPROVED'`로 찾으면 `uk_payment_one_pending`의 간격까지 잠가 다른 예약의 결제 생성이 기다렸다(실측).

## 감수하는 점
- 취소가 커밋될 때까지 뒤쪽 슬롯(`idx_waitlist_queue`에서 다음 키 쪽)의 대기 등록 INSERT가 잠깐 기다릴 수 있다(실측). 교착 경로는 찾지 못했다. 대기가 길어지면 READ COMMITTED나 잠금 순서 변경을 다시 본다.
- 읽은 상태가 HELD인데 그 사이 결제로 CONFIRMED가 되고 마감도 지났다면 `CANCEL_DEADLINE_PASSED`가 아니라 `INVALID_STATE`가 나간다. 데이터는 바뀌지 않는다.
- `handOver = WAITLIST`는 예고일 뿐이다. #70이 소비하기 전에 대기자가 취소하거나 모두 한도로 건너뛰면 자리가 개방될 수 있다.
- 실측(MySQL 8.0, REPEATABLE READ, `performance_schema.data_locks`): 예약 `status` UPDATE는 users·slot에 `S,REC_NOT_GAP`을 잡는다(ADR 64의 예약 쪽 추정 확인). 결제 `status` UPDATE는 부모 reservation을 잠그지 않는다. 승인 결제가 없는 비정상 경우에는 결제 조회가 다시 간격 잠금을 잡는다(`approved_flag = 1`로 바꾼 뒤 실측).
- #47 결제 생성이 무엇을 잠그는지 아직 정해지지 않았다. 다른 예약이나 슬롯을 잠그면 위 실측을 다시 본다.
