package com.fairplay.waitlist.dto;

import com.fairplay.waitlist.domain.Waitlist;
import com.fairplay.waitlist.domain.WaitlistStatus;

/** 대기 등록 응답 (docs/api-spec.md 7번). rank는 내 순번, ahead는 내 앞의 대기 수다. */
public record WaitlistResponse(Long waitlistId, WaitlistStatus status, int rank, int ahead) {

  public static WaitlistResponse of(Waitlist waitlist, int ahead) {
    return new WaitlistResponse(waitlist.getId(), waitlist.getStatus(), ahead + 1, ahead);
  }
}
