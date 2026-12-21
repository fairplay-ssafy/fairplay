package com.fairplay.reservation.dto;

/** 임시 예약 처리 결과. created가 false면 이미 있던 예약이다 (201과 200을 구분). */
public record HoldResult(boolean created, ReservationResponse reservation) {}
