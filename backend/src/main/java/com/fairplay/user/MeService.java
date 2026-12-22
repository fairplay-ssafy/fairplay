package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.dto.MeResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 내 정보 조회·알림 수신 동의 변경 (docs/api-spec.md 3번). */
@Service
@RequiredArgsConstructor
public class MeService {

  private final UserRepository userRepository;

  /** 세션은 있는데 users 행이 없으면 로그인 상태가 아닌 것으로 보고 UNAUTHORIZED. */
  @Transactional(readOnly = true)
  public MeResponse getMe(Long userId) {
    return userRepository
        .findById(userId)
        .map(MeResponse::from)
        .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
  }

  /** notify_opt_in 한 컬럼만 바꾸고, 바뀐 행을 다시 읽어 GET과 같은 형태로 돌려준다. */
  @Transactional
  public MeResponse updateNotifyOptIn(Long userId, boolean notifyOptIn) {
    if (userRepository.updateNotifyOptIn(userId, notifyOptIn) == 0) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    return getMe(userId);
  }
}
