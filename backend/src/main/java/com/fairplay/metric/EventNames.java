package com.fairplay.metric;

import java.util.Set;

/** 받을 수 있는 행동 로그 이름. docs/api-spec.md 9번 POST /api/events와 글자까지 같게 둔다. */
public final class EventNames {

  /** 앱 8종 */
  public static final Set<String> APP =
      Set.of(
          "reserve_click",
          "waitlist_click",
          "pay_click",
          "pay_retry_click",
          "notification_open",
          "home_card_click",
          "slot_list_refresh",
          "search_submit");

  /** 랜딩 3종 */
  public static final Set<String> LANDING =
      Set.of("hero_cta_click", "signup_submit", "usability_optin");

  private EventNames() {}

  public static boolean isAllowed(String name) {
    return APP.contains(name) || LANDING.contains(name);
  }
}
