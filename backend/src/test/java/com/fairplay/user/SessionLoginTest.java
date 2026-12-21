package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.mock.web.*;

class SessionLoginTest {
  private static final long TIMEOUT_SECONDS = 30;

  @RepeatedTest(50)
  @org.junit.jupiter.api.DisplayName("동시 로그인이 이전 세션 무효화로 경합해도 서로 다른 새 세션을 만든다")
  void concurrentLoginsReplaceInvalidatedSessionIndependently() throws Exception {
    var previous = new ContendedSession();
    previous.setAttribute("oldAttribute", "old");
    var executor = Executors.newFixedThreadPool(2);
    try {
      var first = executor.submit(() -> login(1L, previous));
      var second = executor.submit(() -> login(2L, previous));
      var firstSession = first.get(30, TimeUnit.SECONDS);
      var secondSession = second.get(30, TimeUnit.SECONDS);
      assertThat(previous.successfulInvalidations).isEqualTo(1);
      assertThat(previous.alreadyInvalidatedFailures).isEqualTo(1);
      assertThat(firstSession.getId())
          .isNotEqualTo(previous.getId())
          .isNotEqualTo(secondSession.getId());
      assertThat(firstSession.getAttribute("oldAttribute")).isNull();
      assertThat(secondSession.getAttribute("oldAttribute")).isNull();
      assertThat(id(firstSession)).isEqualTo(1L);
      assertThat(id(secondSession)).isEqualTo(2L);
    } finally {
      executor.shutdownNow();
    }
  }

  private static Long id(jakarta.servlet.http.HttpSession session) {
    return ((LoginUser)
            ((org.springframework.security.core.context.SecurityContext)
                    session.getAttribute("SPRING_SECURITY_CONTEXT"))
                .getAuthentication()
                .getPrincipal())
        .userId();
  }

  private static jakarta.servlet.http.HttpSession login(Long id, MockHttpSession previous) {
    var request =
        new MockHttpServletRequest() {
          @Override
          public HttpSession getSession(boolean create) {
            HttpSession session = super.getSession(false);
            if (session == null && create) {
              // MockHttpSession의 기본 ID 카운터는 동시 생성에 안전하지 않다.
              session = new MockHttpSession(getServletContext(), UUID.randomUUID().toString());
              setSession(session);
            }
            return session;
          }
        };
    request.setSession(previous);
    try {
      new SessionLogin().login(id, request, new MockHttpServletResponse());
      return request.getSession(false);
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
  }

  private static class ContendedSession extends MockHttpSession {
    private final CountDownLatch invalidating = new CountDownLatch(2);
    private int successfulInvalidations;
    private int alreadyInvalidatedFailures;

    @Override
    public void invalidate() {
      // 두 요청이 이전 세션 참조를 얻을 때까지 실제 무효화를 지연한다.
      invalidating.countDown();
      try {
        if (!invalidating.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          throw new AssertionError("두 요청이 모두 세션 무효화에 진입하지 못했다");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("세션 무효화 경합 대기가 중단됐다", e);
      }

      synchronized (this) {
        try {
          super.invalidate();
          successfulInvalidations++;
        } catch (IllegalStateException e) {
          alreadyInvalidatedFailures++;
          throw e;
        }
      }
    }
  }
}
