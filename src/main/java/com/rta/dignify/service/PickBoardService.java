package com.rta.dignify.service;

import com.rta.dignify.domain.*;
import com.rta.dignify.dto.feed.FeedItem;
import com.rta.dignify.dto.pick.*;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/// Picks 화면 1.4.0(`TODO.md` P1-d). 구버전 앱의 `GET /picks`(PickService)는 그대로 둔다.
///
/// 유저 픽(`picks`)·에디터 픽(`curation_sets`)·주간 추천(`weekly_picks`)을 [Entry] 하나로 접어 같은 카드로 내보낸다.
/// ponytail: 캐시 없음. 메인 1번은 요청마다 전체 픽을 읽어 순위를 매긴다(픽 수백 개 규모) — 느려지면 유저·날짜 키로 순위만 캐시.
@RequiredArgsConstructor
@Service
public class PickBoardService {

    static final int PAGE_SIZE = 10;
    static final int EDITOR_HEAD = 3;
    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public static final String USER = "user";
    public static final String EDITOR = "editor";
    public static final String WEEKLY = "weekly";

    private final PickRepository pickRepository;
    private final PickTrackRepository pickTrackRepository;
    private final PickReactionRepository pickReactionRepository;
    private final CurationSetRepository curationSetRepository;
    private final WeeklyPickRepository weeklyPickRepository;
    private final TrackRepository trackRepository;
    private final UserHypeTrackRepository userHypeTrackRepository;

    /// 카드 재료. `tracks`는 재생 순서, 꺼진 곡은 뺀 뒤다(재생되는 곡만 센다).
    /// `coverUrl`은 직접 올린 사진이나 고른 곡의 앨범일 때만, 아니면 null(첫 곡 앨범).
    record Entry(String kind, Long id, String title, User owner, String description, String coverUrl, Instant publishedAt, List<Track> tracks) {}

    record Ranked(Entry entry, String reason) {}

    // ---------- 메인 ----------

    @Transactional(readOnly = true)
    public PickHome home(Long userId) {
        Cards cards = new Cards(userId);
        List<Ranked> match = matchOrder(userId, cards).stream().limit(PAGE_SIZE).toList();
        Set<Long> shownUserPicks = match.stream()
                .filter(r -> USER.equals(r.entry().kind()))
                .map(r -> r.entry().id())
                .collect(Collectors.toSet());

        // 1번에 나온 픽(최대 10)과 곡이 다 꺼진 픽을 빼고도 10개가 남도록 넉넉히 읽는다.
        List<Pick> recent = pickRepository.findLatest(null, PageRequest.of(0, PAGE_SIZE * 3)).stream()
                .filter(p -> !shownUserPicks.contains(p.getId()))
                .toList();
        List<Entry> latest = userEntries(recent).stream().limit(PAGE_SIZE).toList();

        return new PickHome(
                cards.of(match.stream().map(Ranked::entry).toList()).stream()
                        .map(withReason(match)).toList(),
                cards.of(latest));
    }

    /// 1번 전체보기. 후보가 한 페이지(10)를 넘으면 같은 순서를 끝없이 반복한다 — 끝이 없다는 게 기획이다.
    @Transactional(readOnly = true)
    public PickCardPage matchPage(Long userId, String cursor) {
        int page = parsePage(cursor);
        Cards cards = new Cards(userId);
        List<Ranked> order = matchOrder(userId, cards);
        int n = order.size();
        if (n == 0 || (n <= PAGE_SIZE && page > 0)) return new PickCardPage(List.of(), null);
        if (n <= PAGE_SIZE) {
            return new PickCardPage(cards.of(order.stream().map(Ranked::entry).toList()).stream()
                    .map(withReason(order)).map(c -> c.withRanking(c.reason(), 0)).toList(), null);
        }

        List<Ranked> slice = new ArrayList<>();
        List<Integer> rounds = new ArrayList<>();
        for (int i = page * PAGE_SIZE; i < (page + 1) * PAGE_SIZE; i++) {
            slice.add(order.get(i % n));
            rounds.add(i / n);
        }
        // 한 페이지에 같은 픽이 두 바퀴로 겹칠 수 있다(n이 10~19) — 카드는 위치별로 만든다.
        Map<String, PickCard> byKey = cards.of(slice.stream().map(Ranked::entry).distinct().toList()).stream()
                .collect(Collectors.toMap(c -> c.kind() + c.id(), Function.identity()));
        List<PickCard> items = new ArrayList<>();
        for (int i = 0; i < slice.size(); i++) {
            Ranked r = slice.get(i);
            PickCard card = byKey.get(r.entry().kind() + r.entry().id());
            if (card != null) items.add(card.withRanking(r.reason(), rounds.get(i)));
        }
        return new PickCardPage(items, String.valueOf(page + 1));
    }

    /// 2번 전체보기 — 최신순 무한 스크롤. 1번과 겹쳐도 뺀다는 규칙은 메인에만 있다.
    @Transactional(readOnly = true)
    public PickCardPage latestPage(Long userId, String cursor) {
        Long before = cursor == null ? null : parseLong(cursor);
        List<Pick> picks = pickRepository.findLatest(before, PageRequest.of(0, PAGE_SIZE + 1));
        boolean hasMore = picks.size() > PAGE_SIZE;
        if (hasMore) picks = picks.subList(0, PAGE_SIZE);
        String next = hasMore ? String.valueOf(picks.getLast().getId()) : null;
        return new PickCardPage(new Cards(userId).of(userEntries(picks)), next);
    }

    // ---------- 상세 · 다른 픽 ----------

    @Transactional(readOnly = true)
    public PickDetail detail(Long userId, String kind, Long id) {
        Entry entry = load(userId, kind, id);
        if (entry.tracks().isEmpty()) throw new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST);

        List<Long> trackIds = entry.tracks().stream().map(Track::getId).toList();
        Set<Long> hyped = userId == null ? Set.of() : userHypeTrackRepository.findHypedTrackIds(userId, trackIds);
        List<FeedItem> tracks = entry.tracks().stream().map(t -> FeedItem.from(t, hyped.contains(t.getId()))).toList();
        return new PickDetail(
                new Cards(userId).of(List.of(entry)).getFirst(),
                topGenres(entry.tracks(), Integer.MAX_VALUE),
                tracks,
                others(userId, entry).size());
    }

    /// 상세 아래 「다른 픽」 줄과 그 전체보기. 유저 픽 = 그 유저의 다른 픽, 에디터 = 다른 세트, 주간 = 내 지난 주간 추천.
    @Transactional(readOnly = true)
    public PickCardPage othersPage(Long userId, String kind, Long id, String cursor) {
        int page = parsePage(cursor);
        List<Entry> all = others(userId, load(userId, kind, id));
        int from = Math.min(page * PAGE_SIZE, all.size());
        int to = Math.min(from + PAGE_SIZE, all.size());
        return new PickCardPage(new Cards(userId).of(all.subList(from, to)), to < all.size() ? String.valueOf(page + 1) : null);
    }

    private List<Entry> others(Long userId, Entry entry) {
        return switch (entry.kind()) {
            case USER -> userEntries(pickRepository.findActiveByUserId(entry.owner().getId()).stream()
                    .filter(p -> !p.getId().equals(entry.id())).toList());
            case EDITOR -> editorEntries(curationSetRepository.findAllByOrderByPublishedAtDescIdDesc().stream()
                    .filter(s -> !s.getId().equals(entry.id())).toList());
            default -> weeklyEntries(weeklyPickRepository.findByUserIdOrderByWeekStartDesc(userId).stream()
                    .filter(w -> !w.getId().equals(entry.id())).toList());
        };
    }

    private Entry load(Long userId, String kind, Long id) {
        List<Entry> found = switch (kind) {
            case USER -> userEntries(pickRepository.findById(id).filter(p -> !p.getIsDeleted()).stream().toList());
            case EDITOR -> editorEntries(curationSetRepository.findById(id).stream().toList());
            // 주간 추천은 그 유저 몫이다 — 남의 것은 없는 것으로 답한다.
            case WEEKLY -> weeklyEntries(weeklyPickRepository.findById(id)
                    .filter(w -> userId != null && w.getUser().getId().equals(userId)).stream().toList());
            default -> List.of();
        };
        if (found.isEmpty()) throw new BusinessException(ErrorCode.PICK_DOES_NOT_EXIST);
        return found.getFirst();
    }

    // ---------- 1번 순서 ----------

    /// 주간 추천(가장 최근 1건) → 에디터 최신 3 → 취향 맞춤 유저 픽 → 나머지 에디터.
    List<Ranked> matchOrder(Long userId, Cards cards) {
        List<Ranked> order = new ArrayList<>();
        if (userId != null) {
            weeklyPickRepository.findByUserIdOrderByWeekStartDesc(userId).stream().limit(1)
                    .map(w -> weeklyEntries(List.of(w))).flatMap(List::stream)
                    .forEach(e -> order.add(new Ranked(e, WEEKLY)));
        }
        List<Entry> editors = editorEntries(curationSetRepository.findAllByOrderByPublishedAtDescIdDesc());
        editors.stream().limit(EDITOR_HEAD).forEach(e -> order.add(new Ranked(e, EDITOR)));

        List<Entry> candidates = userEntries(pickRepository.findAllActive()).stream()
                .filter(e -> userId == null || !e.owner().getId().equals(userId))
                .toList();
        order.addAll(rankByTaste(userId, candidates, cards));

        editors.stream().skip(EDITOR_HEAD).forEach(e -> order.add(new Ranked(e, EDITOR)));
        return order;
    }

    /// 곡 겹침 → 아티스트 겹침 → 장르 점수 사전순. 무드는 안 본다. 동점은 유저·날짜 고정 시드로 섞는다(하루 동안 순서가 안 흔들린다).
    /// 좋아요가 없거나 게스트면 🔥순.
    private List<Ranked> rankByTaste(Long userId, List<Entry> candidates, Cards cards) {
        List<Entry> shuffled = new ArrayList<>(candidates.stream().sorted(Comparator.comparing(Entry::id)).toList());
        Collections.shuffle(shuffled, new Random(Objects.hash(userId, LocalDate.now(KST))));

        List<Track> liked = userId == null ? List.of() : trackRepository.findHypedByUserIdFetchGenre(userId);
        if (liked.isEmpty()) {
            Map<Long, Long> fires = cards.fireCounts(shuffled);
            return shuffled.stream()
                    .sorted(Comparator.comparing((Entry e) -> fires.getOrDefault(e.id(), 0L)).reversed())
                    .map(e -> new Ranked(e, "fire"))
                    .toList();
        }

        Set<Long> likedTracks = liked.stream().map(Track::getId).collect(Collectors.toSet());
        Set<String> likedArtists = liked.stream().map(PickBoardService::artistKey).collect(Collectors.toSet());
        Map<Long, Long> likedPerGenre = liked.stream().collect(Collectors.groupingBy(t -> t.getGenre().getId(), Collectors.counting()));

        record Score(Entry entry, long tracks, long artists, double genre) {}
        return shuffled.stream()
                .map(e -> new Score(e,
                        e.tracks().stream().filter(t -> likedTracks.contains(t.getId())).count(),
                        e.tracks().stream().filter(t -> likedArtists.contains(artistKey(t))).count(),
                        // 픽 곡 하나하나가 내 좋아요 장르 비율을 얼마나 받는지의 평균 — 내가 많이 좋아한 장르일수록 높다.
                        e.tracks().stream().mapToDouble(t -> likedPerGenre.getOrDefault(t.getGenre().getId(), 0L)).sum()
                                / liked.size() / e.tracks().size()))
                .sorted(Comparator.comparingLong(Score::tracks).reversed()
                        .thenComparing(Comparator.comparingLong(Score::artists).reversed())
                        .thenComparing(Comparator.comparingDouble(Score::genre).reversed()))
                .map(s -> new Ranked(s.entry(), s.tracks() > 0 ? "track" : s.artists() > 0 ? "artist" : s.genre() > 0 ? "genre" : "none"))
                .toList();
    }

    private static String artistKey(Track t) {
        return t.getArtistName().toLowerCase(Locale.ROOT);
    }

    private static Function<PickCard, PickCard> withReason(List<Ranked> ranked) {
        Map<String, String> reasons = new HashMap<>();
        ranked.forEach(r -> reasons.putIfAbsent(r.entry().kind() + r.entry().id(), r.reason()));
        return c -> c.withRanking(reasons.get(c.kind() + c.id()), null);
    }

    // ---------- Entry 만들기 ----------

    /// 곡이 다 꺼진 픽은 빠진다(재생할 게 없다).
    private List<Entry> userEntries(List<Pick> picks) {
        if (picks.isEmpty()) return List.of();
        Map<Long, List<Track>> tracksByPick = pickTrackRepository.findPickTracksByPickIds(picks.stream().map(Pick::getId).toList()).stream()
                .filter(pt -> pt.getTrack().getIsActive())
                .collect(Collectors.groupingBy(pt -> pt.getPick().getId(), Collectors.mapping(PickTrack::getTrack, Collectors.toList())));
        return picks.stream()
                .filter(p -> tracksByPick.containsKey(p.getId()))
                .map(p -> new Entry(USER, p.getId(), p.getTitle(), p.getUser(), p.getDescription(), chosenCover(p, tracksByPick.get(p.getId())), p.getCreatedAt(), tracksByPick.get(p.getId())))
                .toList();
    }

    /// 사진 → 고른 곡의 앨범 → null. `tracks`는 활성 곡뿐이라 고른 곡이 꺼졌으면 null로 떨어져 첫 곡을 따라간다.
    private static String chosenCover(Pick pick, List<Track> tracks) {
        if (pick.getCoverUrl() != null) return pick.getCoverUrl();
        return tracks.stream().filter(t -> t.getId().equals(pick.getCoverTrackId()))
                .map(Track::getArtworkUrl).findFirst().orElse(null);
    }

    private List<Entry> editorEntries(List<CurationSet> sets) {
        Map<Long, Track> tracks = tracksById(sets.stream().flatMap(s -> s.getTrackIds().stream()).toList());
        return sets.stream()
                .map(s -> new Entry(EDITOR, s.getId(), s.getTitle(), null, null, null, s.getPublishedAt(), inOrder(s.getTrackIds(), tracks)))
                .filter(e -> !e.tracks().isEmpty())
                .toList();
    }

    private List<Entry> weeklyEntries(List<WeeklyPick> weeklies) {
        Map<Long, Track> tracks = tracksById(weeklies.stream().flatMap(w -> w.getTrackIds().stream()).toList());
        return weeklies.stream()
                .map(w -> new Entry(WEEKLY, w.getId(), null, null, null, null, w.getCreatedAt(), inOrder(w.getTrackIds(), tracks)))
                .filter(e -> !e.tracks().isEmpty())
                .toList();
    }

    private Map<Long, Track> tracksById(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return trackRepository.findAllByIdInFetchGenre(ids.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(Track::getId, Function.identity()));
    }

    private static List<Track> inOrder(List<Long> ids, Map<Long, Track> tracks) {
        return ids.stream().map(tracks::get).filter(t -> t != null && t.getIsActive()).toList();
    }

    /// 장르 개수 내림차순, 동수면 앞 곡의 장르가 먼저(stable sort).
    static List<String> topGenres(List<Track> tracks, int limit) {
        boolean ko = "ko".equals(LocaleContextHolder.getLocale().getLanguage());
        Map<String, Long> counts = tracks.stream()
                .map(t -> ko ? t.getGenre().getGenreNameKo() : t.getGenre().getGenreNameEn())
                .collect(Collectors.groupingBy(Function.identity(), LinkedHashMap::new, Collectors.counting()));
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    // ---------- 카드 ----------

    /// 한 요청 안에서 보는 사람 기준으로 카드를 만든다. 🔥는 유저 픽에만 있다.
    final class Cards {
        private final Long viewerId;

        Cards(Long viewerId) {
            this.viewerId = viewerId;
        }

        Map<Long, Long> fireCounts(List<Entry> entries) {
            List<Long> ids = userIds(entries);
            if (ids.isEmpty()) return Map.of();
            return pickReactionRepository.countPickReactionsByPickIds(ids).stream()
                    .collect(Collectors.groupingBy(PickReactionCount::pickId, Collectors.summingLong(PickReactionCount::count)));
        }

        List<PickCard> of(List<Entry> entries) {
            Map<Long, Long> fires = fireCounts(entries);
            List<Long> ids = userIds(entries);
            Set<Long> mine = viewerId == null || ids.isEmpty() ? Set.of()
                    : pickReactionRepository.findPickReactionsByUserIdInPickIds(ids, viewerId).stream()
                    .map(pr -> pr.getPick().getId()).collect(Collectors.toSet());
            return entries.stream().map(e -> {
                boolean user = USER.equals(e.kind());
                return new PickCard(e.kind(), e.id(), e.title(),
                        user ? e.owner().getNickname() : null,
                        user && e.owner().getId().equals(viewerId),
                        e.publishedAt(),
                        e.tracks().size(),
                        topGenres(e.tracks(), 2),
                        e.coverUrl() != null ? e.coverUrl() : e.tracks().getFirst().getArtworkUrl(),
                        e.description(),
                        user ? fires.getOrDefault(e.id(), 0L) : 0L,
                        user && mine.contains(e.id()),
                        null, null);
            }).toList();
        }

        private List<Long> userIds(List<Entry> entries) {
            return entries.stream().filter(e -> USER.equals(e.kind())).map(Entry::id).distinct().toList();
        }
    }

    private static int parsePage(String cursor) {
        if (cursor == null) return 0;
        long page = parseLong(cursor);
        if (page < 0 || page > 10_000) throw new BusinessException(ErrorCode.CURSOR_INVALID);
        return (int) page;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new BusinessException(ErrorCode.CURSOR_INVALID);
        }
    }
}
