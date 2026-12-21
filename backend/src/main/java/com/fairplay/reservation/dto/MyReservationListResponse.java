package com.fairplay.reservation.dto;

import java.util.List;

/** counts는 고른 탭과 관계없이 두 탭의 건수를 모두 담는다. */
public record MyReservationListResponse(Counts counts, List<MyReservationResponse> items) {

  public record Counts(int upcoming, int past) {}
}
