package com.rta.dignify.repository;

import com.rta.dignify.domain.CurationSet;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CurationSetRepository extends JpaRepository<CurationSet, Long> {
    /// ponytail: 세트는 주 1회라 통째로 읽는다. 수백 개가 되면 페이지 쿼리로.
    List<CurationSet> findAllByOrderByPublishedAtDescIdDesc();
}
