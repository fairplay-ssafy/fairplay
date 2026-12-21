package com.fairplay.reservation.dto;

import java.util.List;

/** 결제가 필요한 예약이 없으면 items가 빈 배열이다. */
public record ActiveReservationListResponse(List<ActiveReservationResponse> items) {}
