package com.rta.dignify.service;

import com.rta.dignify.client.google.CoverPhotoGateway;
import com.rta.dignify.domain.*;
import com.rta.dignify.dto.pick.CoverPhotoResponse;
import com.rta.dignify.dto.pick.PickCreate;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/// 커버 사진 올리기 → 「내 사진」 → 픽 게시 때 검수(`TODO.md` P1-d 5). GCS·Vision은 가짜로 바꾼다.
@SpringBootTest
@Transactional
class PickCoverServiceTest {

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 1};

    @MockitoBean CoverPhotoGateway gateway;
    @Autowired PickCoverService pickCoverService;
    @Autowired PickService pickService;
    @Autowired PickBoardService pickBoardService;
    @Autowired PickRepository pickRepository;
    @Autowired UserRepository userRepository;
    @Autowired GenreRepository genreRepository;
    @Autowired TrackRepository trackRepository;

    User me, other;
    Track track;

    @BeforeEach
    void setUp() {
        me = userRepository.save(User.create("me@dignify.app", "me"));
        other = userRepository.save(User.create("other@dignify.app", "other"));
        Genre genre = genreRepository.save(Genre.create("Rock", "락"));
        track = trackRepository.save(Track.create("ext-c", "A", "Al", "T", "https://p", "https://v", "https://art/album.jpg", Instant.now(), genre, "KR", "ITUNES"));
        when(gateway.upload(anyString(), any())).thenAnswer(inv -> "https://storage.googleapis.com/b/" + inv.getArgument(0));
    }

    @Test
    @DisplayName("통과한 사진은 픽 커버가 되고, 같은 사진을 다시 고르면 Vision을 또 부르지 않는다")
    void passedPhotoBecomesCover() {
        CoverPhotoResponse photo = pickCoverService.upload(me.getId(), JPEG);
        assertThat(photo.url()).startsWith("https://storage.googleapis.com/b/covers/" + me.getId() + "/").endsWith(".jpg");
        assertThat(pickCoverService.myPhotos(me.getId())).extracting(CoverPhotoResponse::id).containsExactly(photo.id());

        when(gateway.isSafe(anyString())).thenReturn(true);
        String url = pickCoverService.approvedCoverUrl(me.getId(), photo.id());
        pickService.createPick(me.getId(), new PickCreate(null, List.of(track.getId()), null, photo.id(), null), url);
        pickCoverService.approvedCoverUrl(me.getId(), photo.id());
        verify(gateway, times(1)).isSafe(anyString());

        Pick pick = pickRepository.findActiveByUserId(me.getId()).getFirst();
        assertThat(pickBoardService.detail(me.getId(), "user", pick.getId()).pick().coverUrl()).isEqualTo(photo.url());
        assertThat(pickCoverService.approvedCoverUrl(me.getId(), null)).isNull();   // 앨범 커버
    }

    @Test
    @DisplayName("차단되면 전용 에러코드, GCS에서 지우고 「내 사진」에서도 빠진다. 남의 사진은 404, JPEG 아니면 400")
    void blockedAndInvalid() {
        CoverPhotoResponse photo = pickCoverService.upload(me.getId(), JPEG);
        when(gateway.isSafe(anyString())).thenReturn(false);

        assertThatThrownBy(() -> pickCoverService.approvedCoverUrl(me.getId(), photo.id()))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.PICK_COVER_BLOCKED);
        verify(gateway).delete(anyString());
        assertThat(pickCoverService.myPhotos(me.getId())).isEmpty();
        // 다시 골라도 차단(Vision 재호출 없이)
        assertThatThrownBy(() -> pickCoverService.approvedCoverUrl(me.getId(), photo.id()))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.PICK_COVER_BLOCKED);
        verify(gateway, times(1)).isSafe(anyString());

        CoverPhotoResponse mine = pickCoverService.upload(me.getId(), JPEG);
        assertThatThrownBy(() -> pickCoverService.approvedCoverUrl(other.getId(), mine.id()))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.PICK_COVER_NOT_FOUND);
        assertThatThrownBy(() -> pickCoverService.upload(me.getId(), new byte[]{1, 2, 3, 4}))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.PICK_COVER_INVALID);
    }

    @Test
    @DisplayName("Vision 호출이 실패하면 통과로 치지 않고 503")
    void visionFailureIsNotPass() {
        CoverPhotoResponse photo = pickCoverService.upload(me.getId(), JPEG);
        when(gateway.isSafe(anyString())).thenThrow(new IllegalStateException("down"));
        assertThatThrownBy(() -> pickCoverService.approvedCoverUrl(me.getId(), photo.id()))
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.PICK_COVER_UNAVAILABLE);
        assertThat(pickCoverService.myPhotos(me.getId())).hasSize(1);   // 아직 판정 전이라 남는다
    }
}
