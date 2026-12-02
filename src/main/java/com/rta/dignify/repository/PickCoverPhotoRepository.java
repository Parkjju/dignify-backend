package com.rta.dignify.repository;

import com.rta.dignify.domain.PickCoverPhoto;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface PickCoverPhotoRepository extends JpaRepository<PickCoverPhoto, Long> {
    List<PickCoverPhoto> findByUserIdAndStatusInOrderByIdDesc(Long userId, Collection<PickCoverPhoto.Status> statuses, Pageable pageable);

    long countByUserIdAndCreatedAtAfter(Long userId, Instant since);
}
