package com.fairplay.metric;

import com.fairplay.metric.domain.EventLog;
import org.springframework.data.jpa.repository.JpaRepository;

/** event_log는 insert만 한다. 집계(#80)는 SQL로 따로 읽는다. */
public interface EventLogRepository extends JpaRepository<EventLog, Long> {}
