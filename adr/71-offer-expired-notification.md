# 승계 기한을 놓친 사람의 OFFER_EXPIRED 알림은 Consumer가 아니라 만료 트랜잭션에서 남긴다

- 상태: 초안 (확인 필요)
- 날짜: 2026-12-23
- 이슈: #71

## 배경
승계 예약(SUCCESSION HELD)의 기한이 지나면 만료 Scheduler가 예약을 EXPIRED, 대기를 OFFER_EXPIRED로 바꾸고 `OfferExpired`를 outbox에 남긴다. 그 이벤트를 받은 Consumer가 다음 순번에게 배정한다(#71, ADR 70의 `assignNext`). 기한을 놓친 사람에게 OFFER_EXPIRED 알림을 보내야 하는데(이슈 #71), 이 알림을 어느 트랜잭션에서 남길지 정해야 했다. 배정 포기(#45)도 같은 `OfferExpired` 이벤트를 쓴다(docs/api-spec.md 356줄).

## 검토한 방법
- **Consumer에서 배정한 뒤 남기기** (`assignNext`의 `otherUserIds`에 만료된 사람을 넣음): 알림과 다음 배정이 한곳에 모인다 / 포기한 사람에게도 "기한이 지나" 알림이 가고, 만료된 사람의 users 행을 Consumer가 더 잠가야 한다. Kafka가 늦으면 알림도 늦는다
- **만료 트랜잭션(Scheduler)에서 남기기**: 그 사람의 users 행을 이미 FOR UPDATE로 잡고 있어 알림 INSERT가 잠금 순서를 새로 만들지 않는다(ADR 64). 상태 변경과 알림이 같이 커밋·롤백되고, Kafka가 늦어도 알림은 바로 간다 / 알림을 남기는 곳이 만료와 배정 두 곳으로 나뉜다

## 결정과 이유
만료 트랜잭션에서 남긴다. 포기(#45)는 자기 트랜잭션에서 알림을 남기지 않으면 되므로, 같은 이벤트를 써도 알림이 섞이지 않는다. Consumer(`SuccessionService.assignAfterOfferExpired`)는 다음 순번 배정과 그 사람의 OFFERED 알림만 맡고, HANDED_OVER 알림은 없다(docs/events.md 31줄).

이유는 위 비교에서 고른 것으로, 사용자가 확인하지 않았다(밤사이 추천안으로 진행). 확인 필요.

## 감수하는 점
- 대기자가 없어 끝내 일반 개방(#72)되는 경우에도 알림 제목은 "다음 대기자에게 넘어갔어요"다. 문구를 바꾸려면 docs-change가 필요하다.
- 알림을 남기는 곳이 둘(만료·배정)이라, 새 알림 종류를 더할 때 어느 쪽인지 이 ADR을 보고 정한다.
