package com.fairplay.waitlist;

import com.fairplay.waitlist.domain.WaitlistStatus;
import com.fairplay.waitlist.dto.MyWaitlistListResponse;
import com.fairplay.waitlist.dto.MyWaitlistResponse;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 내 대기 · 순번 조회 (docs/api-spec.md 7번). */
@Service
@RequiredArgsConstructor
public class MyWaitlistService {

  /**
   * OFFERED를 결제 기한이 가까운 순으로 먼저, 그다음 WAITING을 등록순으로. 같으면 id 순이다.
   *
   * <p>OFFERED에는 승계 예약이 반드시 있어 expiresAt이 null이 아니다 (docs/erd.md 불변식 ③).
   */
  private static final Comparator<MyWaitlistReader.Row> ORDER =
      Comparator.comparing((MyWaitlistReader.Row row) -> !isOffered(row))
          .thenComparing(
              row -> isOffered(row) ? row.expiresAt().toLocalDateTime() : row.createdAt())
          .thenComparing(MyWaitlistReader.Row::waitlistId);

  private final MyWaitlistReader myWaitlistReader;

  /** 활성 대기(WAITING·OFFERED)만 준다. 끝난 대기의 결과는 알림과 내 예약이 맡는다. */
  @Transactional(readOnly = true)
  public MyWaitlistListResponse getMyWaitlists(Long userId) {
    List<MyWaitlistResponse> items =
        myWaitlistReader.findActive(userId).stream()
            .sorted(ORDER)
            .map(MyWaitlistService::toResponse)
            .toList();
    return new MyWaitlistListResponse(items.size(), WaitlistService.MAX_ACTIVE_WAITLISTS, items);
  }

  private static MyWaitlistResponse toResponse(MyWaitlistReader.Row row) {
    if (isOffered(row)) {
      return new MyWaitlistResponse(
          row.waitlistId(),
          row.status(),
          row.reservationId(),
          row.expiresAt(),
          null,
          null,
          row.slot());
    }
    return new MyWaitlistResponse(
        row.waitlistId(), row.status(), null, null, row.ahead() + 1, row.ahead(), row.slot());
  }

  private static boolean isOffered(MyWaitlistReader.Row row) {
    return row.status() == WaitlistStatus.OFFERED;
  }
}
