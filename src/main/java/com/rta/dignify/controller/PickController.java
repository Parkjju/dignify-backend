package com.rta.dignify.controller;

import com.rta.dignify.dto.feed.FeedResponse;
import com.rta.dignify.dto.pick.*;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.service.PickBoardService;
import com.rta.dignify.service.PickCoverService;
import com.rta.dignify.service.PickService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RequiredArgsConstructor
@RequestMapping("/picks")
@RestController
public class PickController {
    private final PickService pickService;
    private final PickBoardService pickBoardService;
    private final PickCoverService pickCoverService;

    // ---- 1.4.0 Picks 화면(`TODO.md` P1-d). 전부 게스트 허용 — 주간 추천만 본인 것이 있어야 보인다. ----

    @GetMapping("/home")
    public PickHome getHome(@AuthenticationPrincipal Long userId) {
        return pickBoardService.home(userId);
    }

    @GetMapping("/match")
    public PickCardPage getMatchPage(@AuthenticationPrincipal Long userId, @RequestParam(required = false) String cursor) {
        return pickBoardService.matchPage(userId, cursor);
    }

    @GetMapping("/latest")
    public PickCardPage getLatestPage(@AuthenticationPrincipal Long userId, @RequestParam(required = false) String cursor) {
        return pickBoardService.latestPage(userId, cursor);
    }

    /// kind = user / editor / weekly. 재생 수는 안 센다(재생은 유저 픽이면 기존 `GET /picks/{id}`).
    @GetMapping("/{kind:user|editor|weekly}/{id}")
    public PickDetail getDetail(@AuthenticationPrincipal Long userId, @PathVariable String kind, @PathVariable Long id) {
        return pickBoardService.detail(userId, kind, id);
    }

    @GetMapping("/{kind:user|editor|weekly}/{id}/others")
    public PickCardPage getOthers(@AuthenticationPrincipal Long userId, @PathVariable String kind, @PathVariable Long id, @RequestParam(required = false) String cursor) {
        return pickBoardService.othersPage(userId, kind, id, cursor);
    }

    @GetMapping
    public PickListResponse getPickList(@AuthenticationPrincipal Long userId, @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "false") boolean mine) {
        if (mine && userId == null) {
            throw new BusinessException(ErrorCode.AUTH_REQUIRED);
        }
        return pickService.getPicks(userId, cursor, mine);
    }

    @GetMapping("/{pickId}")
    public FeedResponse getPickDetail(@AuthenticationPrincipal Long userId, @PathVariable Long pickId) {
        return pickService.getPickDetail(userId, pickId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public void create(@AuthenticationPrincipal Long userId, @RequestBody @Valid PickCreate request) {
        // 검수(Vision)를 픽 저장 트랜잭션 밖에서 먼저 — 외부 호출 동안 DB 커넥션을 잡지 않는다.
        String coverUrl = pickCoverService.approvedCoverUrl(userId, request.coverPhotoId());
        pickService.createPick(userId, request, coverUrl);
    }

    /// 앱이 정사각 1080px JPEG로 잘라 multipart `file`로 올린다. 검수는 여기서 안 하고 픽을 올릴 때 한다.
    @PostMapping(value = "/cover-photos", consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public CoverPhotoResponse uploadCoverPhoto(@AuthenticationPrincipal Long userId, @RequestParam("file") MultipartFile file) throws IOException {
        return pickCoverService.upload(userId, file.getBytes());
    }

    /// 「내 사진」 — 최신순, 차단된 사진 제외. GET `/picks/**`가 게스트 허용이라 여기서 막는다.
    @GetMapping("/cover-photos")
    public List<CoverPhotoResponse> getMyCoverPhotos(@AuthenticationPrincipal Long userId) {
        if (userId == null) throw new BusinessException(ErrorCode.AUTH_REQUIRED);
        return pickCoverService.myPhotos(userId);
    }

    /// 제목·소개·커버·곡 순서 수정. 검수는 게시와 같은 이유로 트랜잭션 밖에서 먼저 한다.
    @PutMapping("/{pickId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@AuthenticationPrincipal Long userId, @PathVariable Long pickId, @RequestBody @Valid PickUpdate request) {
        String coverUrl = pickCoverService.approvedCoverUrl(userId, request.coverPhotoId());
        pickService.updatePick(userId, pickId, request, coverUrl);
    }

    @DeleteMapping("/{pickId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePick(@AuthenticationPrincipal Long userId, @PathVariable Long pickId) {
        pickService.deletePick(userId, pickId);
    }

    @PutMapping("/{pickId}/reaction")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setReaction(@AuthenticationPrincipal Long userId, @PathVariable Long pickId, @RequestBody @Valid PickReactionRequest request) {
        pickService.setReaction(userId, pickId, request);
    }

    @DeleteMapping("/{pickId}/reaction")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteReaction(@AuthenticationPrincipal Long userId, @PathVariable Long pickId) {
        pickService.deleteReaction(userId, pickId);
    }

    @PutMapping("/{pickId}/title")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateTitle(@AuthenticationPrincipal Long userId, @PathVariable Long pickId, @RequestBody @Valid PickTitleUpdate request) {
        pickService.updateTitle(userId, pickId, request);
    }
}
