package com.fairplay.waitlist.dto;

import java.util.List;

/** 내 활성 대기 목록. activeCount는 WAITING·OFFERED 수, limit은 한 사람이 가질 수 있는 활성 대기 수다. */
public record MyWaitlistListResponse(int activeCount, int limit, List<MyWaitlistResponse> items) {}
