package com.fairplay.user;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.stereotype.Component;

@Component
public class SessionLogin {
  public void login(Long userId, HttpServletRequest request, HttpServletResponse response) {
    var previous = request.getSession(false);
    if (previous != null) {
      try {
        previous.invalidate();
      } catch (IllegalStateException ignored) {
        // A concurrent login can invalidate the same previous session first.
      }
    }
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated(
            new LoginUser(userId), null, java.util.List.of()));
    SecurityContextHolder.setContext(context);
    new HttpSessionSecurityContextRepository().saveContext(context, request, response);
    var tokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
    tokens.saveToken(tokens.generateToken(request), request, response);
  }
}
