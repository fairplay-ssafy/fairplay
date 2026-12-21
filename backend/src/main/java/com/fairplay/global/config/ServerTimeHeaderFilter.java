package com.fairplay.global.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 모든 응답 헤더에 X-Server-Time을 넣는다. 프론트 타이머가 기기 시계 대신 이 값으로 보정한다.
 *
 * <p>표시용이다. 결제 기한·만료 판정은 항상 DB NOW(6)으로 한다.
 */
@org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
@Component
public class ServerTimeHeaderFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Server-Time";

  private final Clock clock;

  public ServerTimeHeaderFilter(Clock clock) {
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    response.setHeader(
        HEADER, OffsetDateTime.now(clock).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
    filterChain.doFilter(request, response);
  }
}
