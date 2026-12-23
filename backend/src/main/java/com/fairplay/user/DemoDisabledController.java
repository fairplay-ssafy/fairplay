package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.response.ApiResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * demo가 아닌 profile에서 /api/demo/** 를 404 NOT_FOUND로 답한다 (docs/api-spec.md 1번 "profile 전용").
 *
 * <p>정적 리소스 처리에 맡기지 않고 모든 메서드·하위 경로를 받아 명시적으로 NOT_FOUND를 던진다.
 */
@RestController
@Profile("!demo")
@RequestMapping("/api/demo")
public class DemoDisabledController {

  @RequestMapping("/**")
  public ApiResponse<Void> notFound() {
    throw new BusinessException(ErrorCode.NOT_FOUND);
  }
}
