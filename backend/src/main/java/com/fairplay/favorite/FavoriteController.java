package com.fairplay.favorite;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me/favorites/{facilityId}")
@RequiredArgsConstructor
public class FavoriteController {

  private final FavoriteService favoriteService;

  /** PUT /api/me/favorites/{facilityId} — 즐겨찾기 등록. 이미 등록돼 있어도 204, 본문 없음. */
  @PutMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void add(@AuthenticationPrincipal LoginUser user, @PathVariable Long facilityId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    favoriteService.add(user.userId(), facilityId);
  }

  /** DELETE /api/me/favorites/{facilityId} — 즐겨찾기 해제. 이미 해제돼 있어도 204, 본문 없음. */
  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@AuthenticationPrincipal LoginUser user, @PathVariable Long facilityId) {
    if (user == null) {
      throw new BusinessException(ErrorCode.UNAUTHORIZED);
    }
    favoriteService.remove(user.userId(), facilityId);
  }
}
