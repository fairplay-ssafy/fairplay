package com.fairplay.global.history;

import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.global.history.domain.StatusHistory;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StatusHistoryRepository extends JpaRepository<StatusHistory, Long> {

  List<StatusHistory> findByTargetTypeAndTargetIdOrderByIdAsc(
      HistoryTargetType targetType, Long targetId);
}
