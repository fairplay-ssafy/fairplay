package com.fairplay.favorite;

import com.fairplay.favorite.domain.Favorite;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FavoriteRepository extends JpaRepository<Favorite, Long> {

  /**
   * 행이 없으면 ACTIVE로 만들고, 있으면 ACTIVE로 바꾼다. 조회 뒤 insert하면 동시 PUT 중 하나가 uk_favorite_user_facility에
   * 걸리므로 한 문장으로 처리한다.
   */
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "INSERT INTO favorite (user_id, facility_id, status) "
              + "VALUES (:userId, :facilityId, 'ACTIVE') "
              + "ON DUPLICATE KEY UPDATE status = 'ACTIVE'",
      nativeQuery = true)
  void upsertActive(@Param("userId") Long userId, @Param("facilityId") Long facilityId);

  /** ACTIVE인 본인 즐겨찾기를 INACTIVE로 바꾼다. 등록한 적이 없거나 이미 해제했으면 0행이고 정상이다. */
  @Modifying(clearAutomatically = true)
  @Query(
      "UPDATE Favorite f SET f.status = INACTIVE "
          + "WHERE f.userId = :userId AND f.facilityId = :facilityId AND f.status = ACTIVE")
  int deactivateIfActive(@Param("userId") Long userId, @Param("facilityId") Long facilityId);
}
