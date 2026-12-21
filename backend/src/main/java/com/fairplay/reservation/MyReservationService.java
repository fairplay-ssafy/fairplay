package com.fairplay.reservation;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.dto.ActiveReservationListResponse;
import com.fairplay.reservation.dto.ActiveReservationResponse;
import com.fairplay.reservation.dto.MyReservationDetailResponse;
import com.fairplay.reservation.dto.MyReservationListResponse;
import com.fairplay.reservation.dto.MyReservationListResponse.Counts;
import com.fairplay.reservation.dto.MyReservationResponse;
import com.fairplay.reservation.dto.ReservationTab;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 내 예약 조회 (docs/api-spec.md 6번). */
@Service
@RequiredArgsConstructor
public class MyReservationService {

  /** HELD를 결제 기한이 가까운 순으로 먼저, 그다음 CONFIRMED를 이용 일시순으로. */
  private static final Comparator<MyReservationResponse> UPCOMING_ORDER =
      Comparator.comparing((MyReservationResponse r) -> !isHeld(r))
          .thenComparing(r -> isHeld(r) ? r.expiresAt() : r.slot().startAt())
          .thenComparing(MyReservationResponse::reservationId);

  /** 이용 일시가 최근인 순. 같은 슬롯을 취소하고 다시 예약하면 이용 일시가 같아서 id로 가른다. */
  private static final Comparator<MyReservationResponse> PAST_ORDER =
      Comparator.comparing((MyReservationResponse r) -> r.slot().startAt())
          .thenComparing(MyReservationResponse::reservationId)
          .reversed();

  private final MyReservationReader myReservationReader;

  @Transactional(readOnly = true)
  public MyReservationListResponse getMyReservations(Long userId, ReservationTab tab) {
    List<MyReservationReader.Row> rows = myReservationReader.findAll(userId);
    int upcomingCount = (int) rows.stream().filter(MyReservationReader.Row::upcoming).count();
    boolean upcomingTab = tab == ReservationTab.UPCOMING;
    List<MyReservationResponse> items =
        rows.stream()
            .filter(row -> row.upcoming() == upcomingTab)
            .map(MyReservationReader.Row::reservation)
            .sorted(upcomingTab ? UPCOMING_ORDER : PAST_ORDER)
            .toList();
    return new MyReservationListResponse(
        new Counts(upcomingCount, rows.size() - upcomingCount), items);
  }

  /** 없는 예약이면 404, 남의 예약이면 403이다. */
  @Transactional(readOnly = true)
  public MyReservationDetailResponse getMyReservation(Long userId, Long reservationId) {
    MyReservationReader.DetailRow row =
        myReservationReader
            .findDetail(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    if (!row.ownerId().equals(userId)) {
      throw new BusinessException(ErrorCode.FORBIDDEN);
    }
    return row.reservation();
  }

  /** 홈 결제 필요 카드. 예정 탭의 HELD와 같은 예약을 같은 순서로 준다. */
  @Transactional(readOnly = true)
  public ActiveReservationListResponse getActiveReservations(Long userId) {
    return new ActiveReservationListResponse(
        myReservationReader.findHeld(userId).stream()
            .sorted(UPCOMING_ORDER)
            .map(ActiveReservationResponse::from)
            .toList());
  }

  private static boolean isHeld(MyReservationResponse reservation) {
    return reservation.status() == ReservationStatus.HELD;
  }
}
