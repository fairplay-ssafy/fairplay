# 슬롯 목록: 시작한 슬롯은 PAST, 대기 인원은 WAITING만, 범위 밖 날짜는 400

- 상태: 채택
- 날짜: 2026-12-22
- 이슈: #33

## 배경
`GET /api/facilities/{facilityId}/slots`(`docs/api-spec.md` 4번)는 슬롯마다 `state` 5종(PAST → MY_RESERVATION → MY_WAITLIST → AVAILABLE → FULL 순서로 판정)과 `waitingCount`, 내 예약·대기 정보를 준다. 날짜는 "오늘 ~ +7일"이다. 문서는 "지난 슬롯"의 기준, `waitingCount`가 세는 상태, 범위 밖 날짜의 처리, 운영 중단(INACTIVE) 슬롯을 정하지 않았다. 시설 검색(`adr/31-facility-search-matching-and-counts.md`)은 대기 인원에 WAITING·OFFERED를 세고, 예약 실패 `SLOT_FULL`의 `waitingCount`(`ReservationRepository.countWaiting`)는 WAITING만 센다.

## 검토한 방법
- **지난 슬롯**: `start_at <= NOW(6)`(시작하면 PAST) / `end_at <= NOW(6)`(끝나야 PAST)
- **`waitingCount`**: WAITING만 / WAITING·OFFERED
- **범위 밖 날짜**: 400 `INVALID_INPUT` / 200 빈 목록 / 범위 검사 없이 그 날짜 슬롯
- **INACTIVE 슬롯**: 목록에서 빼기 / 새 state로 보여 주기(docs-change 필요)
- **해당 없는 my* 필드**: 키를 두고 null / 키 빼기

## 결정과 이유
pm 계획의 추천을 사용자가 그대로 받았다. 이유는 그 추천의 이유다.
- 시작한 슬롯부터 PAST로 본다(`start_at <= NOW(6)`). 예약 가능 판정(`SlotRepository.countOpen`의 `start_at > NOW(6)`)과 검색의 빈자리 기준을 정확히 뒤집은 것이라, AVAILABLE로 보였는데 예약하면 실패하는 틈이 없다.
- `waitingCount`는 WAITING만 센다. 같은 화면 흐름의 `SLOT_FULL` 응답과 같고, `myRank`(WAITING 중 내 앞 사람 수 + 1)와도 맞는다. "대기 4명"이면 등록 뒤 5번이 된다.
- 날짜가 DB 오늘 ~ +7일 밖이면 400 `INVALID_INPUT`(fields `date`)을 준다. 명세의 범위를 그대로 지키고, 날짜 형식 오류와 같은 모양이다.
- INACTIVE 슬롯은 목록에서 뺀다. 맞는 state가 없고, 검색·상세도 ACTIVE 슬롯만 본다.
- 해당 없는 `myReservationId`·`myWaitlistId`·`myRank`·`myAhead`는 키를 두고 null로 내린다. 시설 상세 응답과 같은 방식이다.
- 자리를 배정받은(OFFERED) 사용자는 같은 슬롯에 승계 HELD 예약이 있으므로(erd 불변식 ③) 판정 순서대로 MY_RESERVATION이 된다. 명세 순서를 그대로 따른다.

## 감수하는 점
- 같은 슬롯이라도 검색 카드의 대기 인원(WAITING·OFFERED)과 슬롯 카드의 대기 인원(WAITING만)이 다를 수 있다. 통일은 따로 다룬다.
- 진행 중인 시간대는 끝나지 않았어도 PAST로 보인다.
- 오래된 링크로 범위 밖 날짜를 열면 목록 대신 오류가 온다. 화면(#38)은 날짜 선택을 오늘 ~ +7일로 막는다.
- 배정받은 사용자의 슬롯은 "내 대기"가 아니라 "내 예약"으로 보인다. "자리 배정됨"을 따로 보여 주려면 state를 새로 만들어야 한다.
