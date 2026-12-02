package com.rta.dignify.service;

import com.rta.dignify.client.google.CoverPhotoGateway;
import com.rta.dignify.domain.PickCoverPhoto;
import com.rta.dignify.domain.PickCoverPhoto.Status;
import com.rta.dignify.domain.User;
import com.rta.dignify.dto.pick.CoverPhotoResponse;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.PickCoverPhotoRepository;
import com.rta.dignify.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/// 픽 커버 사진: 올리기 · 「내 사진」 · 픽 게시 때 검수(`TODO.md` P1-d 5).
///
/// **일부러 `@Transactional`을 안 건다** — GCS·Vision 호출 동안 DB 커넥션(풀 5개)을 붙잡지 않게.
/// 저장은 리포지토리 호출 하나씩이라 각자 커밋된다(차단 판정은 픽 게시가 실패해도 남아야 한다).
@Slf4j
@RequiredArgsConstructor
@Service
public class PickCoverService {

    static final int MAX_BYTES = 5 * 1024 * 1024;
    /// ponytail: 앱은 한 픽에 한 장 올린다. 하루 30장이면 정상 사용은 안 막고 Vision·저장 비용 남용만 막는다.
    static final int DAILY_LIMIT = 30;
    static final int LIST_LIMIT = 50;

    private final PickCoverPhotoRepository pickCoverPhotoRepository;
    private final UserRepository userRepository;
    private final CoverPhotoGateway gateway;

    public CoverPhotoResponse upload(Long userId, byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0 || jpeg.length > MAX_BYTES || !isJpeg(jpeg)) {
            throw new BusinessException(ErrorCode.PICK_COVER_INVALID);
        }
        if (pickCoverPhotoRepository.countByUserIdAndCreatedAtAfter(userId, Instant.now().minus(1, ChronoUnit.DAYS)) >= DAILY_LIMIT) {
            throw new BusinessException(ErrorCode.PICK_COVER_DAILY_LIMIT);
        }
        User user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        String objectName = "covers/" + userId + "/" + UUID.randomUUID() + ".jpg";
        String url;
        try {
            url = gateway.upload(objectName, jpeg);
        } catch (RuntimeException e) {
            log.error("[cover] GCS 업로드 실패 user={}", userId, e);
            throw new BusinessException(ErrorCode.PICK_COVER_UNAVAILABLE);
        }
        PickCoverPhoto photo = pickCoverPhotoRepository.save(PickCoverPhoto.create(user, objectName, url));
        return new CoverPhotoResponse(photo.getId(), photo.getUrl());
    }

    /// 최신순. 차단된 사진은 안 보인다(기획 추천안 — 다시 고를 수 없게).
    public List<CoverPhotoResponse> myPhotos(Long userId) {
        return pickCoverPhotoRepository.findByUserIdAndStatusInOrderByIdDesc(userId, List.of(Status.PENDING, Status.PASSED), PageRequest.of(0, LIST_LIMIT))
                .stream().map(p -> new CoverPhotoResponse(p.getId(), p.getUrl())).toList();
    }

    /// 픽 게시 직전에 부른다. 처음 쓰는 사진이면 SafeSearch를 돌리고 결과를 남긴다.
    ///
    /// @return 픽에 넣을 커버 URL. `photoId`가 null이면 null(앨범 커버)
    /// @throws BusinessException 남의 사진·없는 사진 404, 차단 422 PICK_COVER_BLOCKED, 검수 호출 실패 503
    public String approvedCoverUrl(Long userId, Long photoId) {
        if (photoId == null) return null;
        PickCoverPhoto photo = pickCoverPhotoRepository.findById(photoId)
                .filter(p -> p.getUser().getId().equals(userId))
                .orElseThrow(() -> new BusinessException(ErrorCode.PICK_COVER_NOT_FOUND));

        if (photo.getStatus() == Status.PENDING) {
            boolean safe;
            try {
                safe = gateway.isSafe(photo.getObjectName());
            } catch (RuntimeException e) {
                // 통과로 치지 않는다 — 앱은 일반 실패 토스트 후 「올리기」로 재시도한다.
                log.error("[cover] SafeSearch 실패 photo={}", photoId, e);
                throw new BusinessException(ErrorCode.PICK_COVER_UNAVAILABLE);
            }
            photo.judge(safe);
            pickCoverPhotoRepository.save(photo);
            if (!safe) {
                log.warn("[cover] 차단 user={} photo={}", userId, photoId);
                try {
                    gateway.delete(photo.getObjectName());   // 공개 버킷이라 바로 내린다
                } catch (RuntimeException e) {
                    log.error("[cover] 차단 사진 삭제 실패 {}", photo.getObjectName(), e);
                }
            }
        }
        if (photo.getStatus() == Status.BLOCKED) throw new BusinessException(ErrorCode.PICK_COVER_BLOCKED);
        return photo.getUrl();
    }

    private static boolean isJpeg(byte[] b) {
        return b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
    }
}
