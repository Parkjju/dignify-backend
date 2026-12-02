package com.rta.dignify.controller;

import com.rta.dignify.dto.feed.FeedResponse;
import com.rta.dignify.dto.pick.*;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.service.PickBoardService;
import com.rta.dignify.service.PickService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RequiredArgsConstructor
@RequestMapping("/picks")
@RestController
public class PickController {
    private final PickService pickService;
    private final PickBoardService pickBoardService;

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
        pickService.createPick(userId, request);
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
