package com.rta.dignify.repository;

import com.rta.dignify.domain.WeeklyPick;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface WeeklyPickRepository extends JpaRepository<WeeklyPick, Long> {
    boolean existsByUserIdAndWeekStart(Long userId, LocalDate weekStart);

    /// 한 유저에 주 1행이라 통째로 읽어도 1년에 52행이다.
    List<WeeklyPick> findByUserIdOrderByWeekStartDesc(Long userId);
}
