package com.fairplay.reservation.dto;

/** 409 SLOT_FULL 응답의 data: 현재 대기(WAITING) 인원. */
public record SlotFullData(int waitingCount) {}
