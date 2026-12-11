package com.rta.dignify.repository;

import com.rta.dignify.domain.Pick;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PickRepository extends JpaRepository<Pick, Long> {
    // 1. 첫페이지 curOfficial NULL fetch
    // 2. official 현재 동일 단계에서 pickId 이어 읽기
    // 3. official FALSE인 케이스 다 읽으면 시딩 단계로 넘어감
    @Query(value = "SELECT p FROM Pick p " +
            "JOIN FETCH p.user " +
            "WHERE p.isDeleted = FALSE " +
            "AND (:curOfficial IS NULL OR (p.isOfficial = :curOfficial AND p.id < :curPickId) OR (:curOfficial = FALSE AND p.isOfficial = TRUE)) AND (:ownerId IS NULL OR p.user.id = :ownerId) " +
            "ORDER BY p.isOfficial ASC, p.id DESC"
    )
    List<Pick> findPage(@Param("curOfficial") Boolean curOfficial, @Param("curPickId") Long curPickId, @Param("ownerId") Long ownerId, Pageable pageable);

    /// 「내 취향과 겹치는 Pick」 후보 전부. ponytail: 픽 수백 개 규모라 통째로 읽어 자바에서 순위를 매긴다.
    /// 수천 개가 되면 후보를 최근 N개로 자르거나 순위를 하루 단위로 캐시한다.
    @Query("SELECT p FROM Pick p JOIN FETCH p.user WHERE p.isDeleted = FALSE")
    List<Pick> findAllActive();

    /// 「새로 올라온 Pick」 — 최신순. 시드 픽도 섞는다(`is_official`로 정렬하지 않는다).
    @Query("SELECT p FROM Pick p JOIN FETCH p.user WHERE p.isDeleted = FALSE AND (:cursor IS NULL OR p.id < :cursor) ORDER BY p.id DESC")
    List<Pick> findLatest(@Param("cursor") Long cursor, Pageable pageable);

    Optional<Pick> findFirstByUserIdAndIsDeletedFalseOrderByIdDesc(Long userId);

    @Query("SELECT p FROM Pick p JOIN FETCH p.user WHERE p.isDeleted = FALSE AND p.user.id = :userId ORDER BY p.id DESC")
    List<Pick> findActiveByUserId(@Param("userId") Long userId);
}
