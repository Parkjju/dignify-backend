package com.rta.dignify.service;

import com.rta.dignify.domain.*;
import com.rta.dignify.dto.feed.FeedItem;
import com.rta.dignify.dto.feed.FeedResponse;
import com.rta.dignify.dto.pick.*;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.global.util.ProfanityFilter;
import com.rta.dignify.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@RequiredArgsConstructor
@Service
public class PickService {

    static final int PAGE_SIZE = 20;
    static final Set<String> ALLOWED_EMOJIS = Set.of("🔥", "🫶", "🥲", "🪩", "👀");
    /// 100 이후는 안 보낸다 — 이 규모에서 도달할 일이 없고, 도달하면 그때 정한다.
    static final Set<Long> REACTION_MILESTONES = Set.of(1L, 5L, 10L, 20L, 50L, 100L);

    static final Duration REPOST_WINDOW = Duration.ofMinutes(10);

    private final PickReactionRepository pickReactionRepository;
    private final PickTrackRepository pickTrackRepository;
    private final PickRepository pickRepository;
    private final UserHypeTrackRepository userHypeTrackRepository;
    private final UserRepository userRepository;
    private final TrackRepository trackRepository;
    /// apns.enabled=false(테스트/로컬)면 PushService 빈이 없다. 직접 주입하면 컨텍스트가 안 뜬다.
    /// ArtistRequestService와 같은 패턴.
    private final ObjectProvider<PushService> pushService;

    @Transactional(readOnly = true)
    public PickListResponse getPicks(Long userId, String cursorString, boolean mine) {
        PickCursor cursor = cursorString == null ? null : PickCursor.parse(cursorString);
        Boolean curOfficial = cursor == null ? null : cursor.official();
        Long curPickId = cursor == null ? null : cursor.pickId();

        List<Pick> pickList = pickRepository.findPage(curOfficial, curPickId, mine ? userId : null, PageRequest.of(0, PickService.PAGE_SIZE + 1));
        boolean hasMore = pickList.size() > PAGE_SIZE;
        if (hasMore) pickList = pickList.subList(0, PAGE_SIZE);
        if (pickList.isEmpty()) return new PickListResponse(List.of(), null, false);

        List<Long> pickIds = pickList.stream().map(Pick::getId).toList();

        Map<Long, List<PickTrack>> tracksByPick = pickTrackRepository.findPickTracksByPickIds(pickIds)
                .stream()
                .collect(Collectors.groupingBy(pt -> pt.getPick().getId(), LinkedHashMap::new, Collectors.toList()));
        Map<Long, Map<String, Long>> reactionsByPick = pickReactionRepository.countPickReactionsByPickIds(pickIds)
                .stream()
                .collect(Collectors.groupingBy(PickReactionCount::pickId, Collectors.toMap(PickReactionCount::emoji, PickReactionCount::count)));
        Map<Long, String> myReactionByPick = userId == null ? Map.of() : pickReactionRepository.findPickReactionsByUserIdInPickIds(pickIds, userId).stream()
                .collect(Collectors.toMap(pr -> pr.getPick().getId(), PickReaction::getEmoji));

        List<PickResponse> items = pickList.stream()
                .filter(p -> !tracksByPick.getOrDefault(p.getId(), List.of()).isEmpty())
                .map(p -> PickResponse.of(p, tracksByPick.get(p.getId()), reactionsByPick.getOrDefault(p.getId(), Map.of()), myReactionByPick.get(p.getId()), userId))
                .toList();
        Pick last = pickList.getLast();

        return new PickListResponse(items, hasMore ? new PickCursor(last.getIsOfficial(), last.getId()).encode() : null, hasMore);
    }

    /// 상세 조회가 곧 재생 진입이라 여기서 재생 수를 센다(`TODO.md` P1). 읽기 전용이 아니게 된 이유가 그것뿐이다.
    @Transactional
    public FeedResponse getPickDetail(Long userId, Long pickId) {
        Pick pick = pickRepository.findById(pickId).orElseThrow(() -> new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST));
        if (pick.getIsDeleted()) {
            throw new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST);
        }

        List<PickTrack> pickTracks = pickTrackRepository.findPickTracksByPickIds(List.of(pickId));
        if (pickTracks.isEmpty()) {
            throw new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST);
        }

        // 곡이 없거나 지워진 픽에서 걸러진 뒤에 센다 — 404로 끝난 요청은 재생이 아니다.
        pick.play();

        List<Long> trackIdsInPick = pickTracks.stream().map(pt -> pt.getTrack().getId()).toList();
        Set<Long> hypedTrackIdsInPick = userId == null ? Set.of() : userHypeTrackRepository.findHypedTrackIds(userId, trackIdsInPick);
        List<FeedItem> feedItems = pickTracks
                .stream()
                .filter(pt -> pt.getTrack().getIsActive())
                .map(pt -> FeedItem.from(pt.getTrack(), hypedTrackIdsInPick.contains(pt.getTrack().getId())))
                .toList();
        return new FeedResponse(feedItems, null, null, null);
    }

    @Transactional
    public void createPick(Long userId, PickCreate request) {
        createPick(userId, request, null);
    }

    /// @param coverUrl 검수를 통과한 사진 커버(`PickCoverService.approvedCoverUrl`), null이면 앨범 커버
    @Transactional
    public void createPick(Long userId, PickCreate request, String coverUrl) {
        List<Long> trackIds = request.trackIds();
        Map<Long, Track> trackById = trackRepository.findAllById(trackIds).stream()
                .collect(Collectors.toMap(Track::getId, t -> t));
        if (trackById.size() != request.trackIds().size()) {
            throw new BusinessException(ErrorCode.TRACK_NOT_FOUND);
        }

        String title = validatedTitle(request.title());
        String description = validatedDescription(request.description());
        // 잠가 두고 판정한다 — 첫 요청이 아직 저장 중일 때 재시도가 들어와도 줄을 선다.
        User user = userRepository.findByIdForUpdate(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (isRepost(userId, title, description, coverUrl, request)) return;
        Pick newPick = pickRepository.save(Pick.create(user, title, description, coverUrl, request.coverTrackId()));

        List<PickTrack> pickTracks = IntStream.range(0, trackIds.size())
                .mapToObj(i -> PickTrack.create(newPick, trackById.get(trackIds.get(i)), i))
                .toList();
        pickTrackRepository.saveAll(pickTracks);
    }

    /// 게시는 됐는데 앱이 응답을 못 받아 유저가 「올리기」를 다시 누른 요청인가. 맞으면 새로 안 만들고 성공(201)으로 답한다.
    ///
    /// ponytail: 요청 키 없이 내용으로 가른다 — 앱을 안 고쳐도 되고 구버전에도 듣는다. 직전 픽 하나와만 견주므로
    /// 유저가 실패한 줄 알고 내용을 고쳐 올리면 둘이 된다. 그게 실제로 보이면 앱이 요청 키를 보내게 한다.
    private boolean isRepost(Long userId, String title, String description, String coverUrl, PickCreate request) {
        return pickRepository.findFirstByUserIdAndIsDeletedFalseOrderByIdDesc(userId)
                .filter(p -> p.getCreatedAt().isAfter(Instant.now().minus(REPOST_WINDOW)))
                .filter(p -> Objects.equals(p.getTitle(), title)
                        && Objects.equals(p.getDescription(), description)
                        && Objects.equals(p.getCoverUrl(), coverUrl)
                        && Objects.equals(p.getCoverTrackId(), request.coverTrackId()))
                .filter(p -> pickTrackRepository.findPickTracksByPickIds(List.of(p.getId())).stream()
                        .map(pt -> pt.getTrack().getId()).toList().equals(request.trackIds()))
                .isPresent();
    }

    @Transactional
    public void deletePick(Long userId, Long pickId) {
        ownPick(userId, pickId).delete();
    }

    @Transactional
    public void setReaction(Long userId, Long pickId, PickReactionRequest request) {
        User user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        Pick pick = pickRepository.findById(pickId).orElseThrow(() -> new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST));
        String emoji = request.emoji();
        if (pick.getIsDeleted()) {
            throw new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST);
        }
        if (!ALLOWED_EMOJIS.contains(request.emoji())) {
            throw new BusinessException(ErrorCode.INVALID_EMOJI);
        }
        pickReactionRepository.findByPickIdAndUserId(pickId, userId)
                        .ifPresentOrElse(r -> r.changeEmoji(emoji), () -> pickReactionRepository.save(PickReaction.create(pick, user, emoji)));
        notifyIfMilestone(pick, user);
    }

    /// 반응이 마일스톤에 닿았으면 픽 주인에게 푸시한다(§10.5). 반응마다 보내지 않는다.
    ///
    /// `count > maxNotifiedReactions`가 **이모지 교체와 재요청에서 재발송을 막는다** — 둘 다
    /// 카운트가 안 변하고, 직전 발송에서 `max`가 이미 그 값으로 올라가 있다.
    /// 해제(`deleteReaction`)는 여기를 안 부른다.
    private void notifyIfMilestone(Pick pick, User reactor) {
        Long ownerId = pick.getUser().getId();
        // COUNT는 JPQL이라 auto-flush가 걸려 방금 넣은 반응이 보인다.
        long count = pickReactionRepository.countByPickIdExcludingOwner(pick.getId(), ownerId);
        if (count <= pick.getMaxNotifiedReactions() || !REACTION_MILESTONES.contains(count)) {
            return;
        }
        pick.markNotified((int) count);
        // 발송 실패는 whenComplete 콜백에서 끝나 여기로 안 올라온다 — 반응 저장이 푸시 때문에
        // 롤백되지 않는다. apns.enabled=false(테스트/로컬)면 빈이 없어 no-op다.
        pushService.ifAvailable(p -> p.sendPickReaction(ownerId, reactor.getNickname(), count));
    }

    @Transactional
    public void deleteReaction(Long userId, Long pickId) {
        pickReactionRepository.findByPickIdAndUserId(pickId, userId)
                .ifPresent(pickReactionRepository::delete);
    }

    @Transactional
    public void updateTitle(Long userId, Long pickId, PickTitleUpdate request) {
        ownPick(userId, pickId).changeTitle(validatedTitle(request.title()));
    }

    /// 제목·소개·커버·곡 순서를 통째로 바꾼다. 🔥·재생 수·올린 시각은 그대로다.
    /// 검증을 전부 끝낸 뒤에 바꾼다 — 하나라도 막히면 아무것도 안 바뀐다.
    ///
    /// @param coverUrl 검수를 통과한 새 사진 커버(`PickCoverService.approvedCoverUrl`), 없으면 null
    @Transactional
    public void updatePick(Long userId, Long pickId, PickUpdate request, String coverUrl) {
        Pick pick = ownPick(userId, pickId);
        String title = validatedTitle(request.title());
        String description = validatedDescription(request.description());
        reorder(pickId, request.trackIds());

        pick.changeTitle(title);
        pick.changeDescription(description);
        if (!request.keepCover()) pick.changeCover(coverUrl, request.coverTrackId());
    }

    /// 순서만 바꾼다. 픽에 없는 곡·두 번 온 곡·빠진 활성 곡은 400.
    /// 빠진 곡이 비활성이면 맨 뒤에 남긴다 — 상세가 활성 곡만 내려 줘서 앱은 그 곡이 있는 줄 모른다.
    private void reorder(Long pickId, List<Long> trackIds) {
        List<PickTrack> current = pickTrackRepository.findPickTracksByPickIds(List.of(pickId));
        Map<Long, PickTrack> rest = new LinkedHashMap<>();
        current.forEach(pt -> rest.put(pt.getTrack().getId(), pt));

        List<PickTrack> next = new ArrayList<>();
        for (Long trackId : trackIds) {
            PickTrack pickTrack = rest.remove(trackId);
            if (pickTrack == null) throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
            next.add(pickTrack);
        }
        if (rest.values().stream().anyMatch(pt -> pt.getTrack().getIsActive())) {
            throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
        }
        next.addAll(rest.values());
        if (next.equals(current)) return;

        // uq_pick_pos는 행마다 바로 검사한다 — 안 쓰는 음수로 전부 비켜 둔 뒤에 새 자리를 매긴다.
        for (int i = 0; i < next.size(); i++) next.get(i).moveTo(-1 - i);
        pickTrackRepository.flush();
        for (int i = 0; i < next.size(); i++) next.get(i).moveTo(i);
    }

    /// 남의 픽·지운 픽·없는 픽을 전부 같은 404로 답한다(존재를 숨긴다).
    private Pick ownPick(Long userId, Long pickId) {
        return pickRepository.findById(pickId)
                .filter(p -> !p.getIsDeleted() && p.getUser().getId().equals(userId))
                .orElseThrow(() -> new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST));
    }

    /**
     * 픽 제목을 저장 가능한 형태로 만든다. {@code POST /picks}와 {@code PUT /picks/{id}/title}이 함께 쓴다 —
     * 갈라 쓰면 게시에서 막히는 문구가 수정으로는 통과하는 구멍이 생긴다.
     *
     * @param title 클라가 보낸 원본 제목 (null 허용)
     * @return trim한 제목, 또는 제목 없음을 뜻하는 null
     * @throws BusinessException 금칙어가 걸리면 400 PICK_TITLE_BLOCKED
     */
    static final int DESCRIPTION_MAX_LENGTH = 100;
    static final int DESCRIPTION_MAX_NEWLINES = 3;

    /**
     * 한 줄 소개. 앱도 같은 한도로 막지만 서버가 정본이다 — 상세 화면이 「3줄 + 더보기」라 줄바꿈 폭탄이 화면을 민다.
     * 빈 값은 제목과 같은 이유로 null로 접고, 금칙어는 제목과 같은 필터·같은 에러코드로 막는다(앱이 문구를 그대로 띄운다).
     *
     * @throws BusinessException 100자 또는 줄바꿈 3개를 넘으면 400 PICK_DESCRIPTION_INVALID, 금칙어면 400 PICK_TITLE_BLOCKED
     */
    static String validatedDescription(String description) {
        if (description == null) return null;
        String trimmed = description.strip();
        if (trimmed.isEmpty()) return null;
        // \r\n도 한 번으로 센다 — 앱은 \n만 보내지만 길이 한도에서 두 글자로 세여 억울하게 막히지 않게.
        String normalized = trimmed.replace("\r\n", "\n");
        if (normalized.codePointCount(0, normalized.length()) > DESCRIPTION_MAX_LENGTH
                || normalized.chars().filter(c -> c == '\n').count() > DESCRIPTION_MAX_NEWLINES) {
            throw new BusinessException(ErrorCode.PICK_DESCRIPTION_INVALID);
        }
        if (ProfanityFilter.contains(normalized)) {
            throw new BusinessException(ErrorCode.PICK_TITLE_BLOCKED,
                    "ko".equals(LocaleContextHolder.getLocale().getLanguage())
                            ? "쓸 수 없는 표현이 있어요. 소개를 바꿔주세요."
                            : "That description contains a word we can't allow. Try another one.");
        }
        return normalized;
    }

    static String validatedTitle(String title) {
        // trim 후 빈 문자열은 NULL로 접는다 — 빈 문자열과 NULL이 둘 다 "제목 없음"이면
        // 클라의 폴백 제목 판정이 두 갈래로 갈린다.
        if (title == null) return null;
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return null;

        if (ProfanityFilter.contains(trimmed)) {
            // 어떤 단어가 걸렸는지는 말하지 않는다 — 우회 가이드가 된다.
            // 이 message는 iOS가 그대로 화면에 띄우는 유일한 서버 문구라 로케일 분기가 필수다
            // (PickComposeView.swift:483). 다른 에러는 클라가 자체 문구로 갈아끼운다.
            throw new BusinessException(ErrorCode.PICK_TITLE_BLOCKED,
                    "ko".equals(LocaleContextHolder.getLocale().getLanguage())
                            ? "쓸 수 없는 표현이 있어요. 제목을 바꿔주세요."
                            : "That title contains a word we can't allow. Try another one.");
        }
        return trimmed;
    }
}
