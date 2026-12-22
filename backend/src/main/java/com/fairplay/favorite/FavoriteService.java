package com.fairplay.favorite;

import com.fairplay.facility.FacilityService;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 즐겨찾기 등록·해제 (docs/api-spec.md 4번). 둘 다 멱등이다.
 *
 * <p>favorite은 status_history의 대상 타입이 아니라서 이력을 남기지 않는다.
 */
@Service
@RequiredArgsConstructor
public class FavoriteService {

  private final FavoriteRepository favoriteRepository;
  private final FacilityService facilityService;

  /**
   * @throws BusinessException NOT_FOUND — 없는 시설이거나 HIDDEN 시설
   */
  @Transactional
  public void add(Long userId, Long facilityId) {
    if (!facilityService.existsActiveFacility(facilityId)) {
      throw new BusinessException(ErrorCode.NOT_FOUND);
    }
    favoriteRepository.upsertActive(userId, facilityId);
  }

  /** 시설 상태를 확인하지 않는다. 숨긴 시설의 즐겨찾기도 해제할 수 있다. */
  @Transactional
  public void remove(Long userId, Long facilityId) {
    favoriteRepository.deactivateIfActive(userId, facilityId);
  }
}
