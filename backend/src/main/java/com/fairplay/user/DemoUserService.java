package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.domain.UserStatus;
import com.fairplay.user.dto.DemoUserResponse;
import com.fairplay.user.dto.DemoUsersResponse;
import com.fairplay.user.dto.LoginResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 시연 계정 목록·전환 (docs/api-spec.md 3번). 대상은 is_demo이면서 ACTIVE인 계정만이다. */
@Service
@Profile("demo")
@RequiredArgsConstructor
public class DemoUserService {

  private final UserRepository userRepository;

  @Transactional(readOnly = true)
  public DemoUsersResponse users() {
    return new DemoUsersResponse(
        userRepository.findDemoUsers(UserStatus.ACTIVE).stream()
            .map(user -> new DemoUserResponse(user.getId(), user.getName(), user.getEmail()))
            .toList());
  }

  /** 일반 계정·탈퇴한 시연 계정·없는 id는 구분하지 않고 NOT_FOUND. */
  @Transactional(readOnly = true)
  public LoginResponse login(Long userId) {
    return userRepository
        .findDemoUser(userId, UserStatus.ACTIVE)
        .map(user -> new LoginResponse(user.getId(), user.getName()))
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
  }
}
