package com.fairplay.global.config;

import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
public class SecurityConfig {
  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper) throws Exception {
    http.authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        HttpMethod.POST,
                        "/api/auth/signup",
                        "/api/auth/login",
                        "/api/demo/login/*",
                        "/api/events",
                        "/api/landing/signups")
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.GET,
                        "/api/time",
                        "/api/demo/users",
                        "/api/facilities",
                        "/api/facilities/*",
                        "/api/facilities/*/slots")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .csrf(
            csrf ->
                csrf.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
        .addFilterAfter(
            new org.springframework.web.filter.OncePerRequestFilter() {
              @Override
              protected void doFilterInternal(
                  jakarta.servlet.http.HttpServletRequest request,
                  HttpServletResponse response,
                  jakarta.servlet.FilterChain chain)
                  throws jakarta.servlet.ServletException, IOException {
                var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                if (token != null) token.getToken();
                chain.doFilter(request, response);
              }
            },
            CsrfFilter.class)
        .requestCache(cache -> cache.disable())
        .logout(logout -> logout.disable())
        .exceptionHandling(
            errors ->
                errors
                    .authenticationEntryPoint(
                        (request, response, error) ->
                            write(response, mapper, ErrorCode.UNAUTHORIZED))
                    .accessDeniedHandler(
                        (request, response, error) ->
                            write(
                                response,
                                mapper,
                                org.springframework.security.core.context.SecurityContextHolder
                                            .getContext()
                                            .getAuthentication()
                                        == null
                                    ? ErrorCode.UNAUTHORIZED
                                    : ErrorCode.FORBIDDEN)));
    return http.build();
  }

  private static void write(HttpServletResponse response, ObjectMapper mapper, ErrorCode code)
      throws IOException {
    response.setStatus(code.getStatus().value());
    response.setContentType("application/json");
    response.setCharacterEncoding("UTF-8");
    mapper.writeValue(response.getWriter(), ApiResponse.error(code));
  }
}
