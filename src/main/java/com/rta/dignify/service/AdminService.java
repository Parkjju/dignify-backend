package com.rta.dignify.service;

import com.rta.dignify.client.itunes.ITunesAPIClient;
import com.rta.dignify.domain.CurationSet;
import com.rta.dignify.domain.CurationTrack;
import com.rta.dignify.domain.PushLog;
import com.rta.dignify.domain.RequestStatus;
import com.rta.dignify.domain.Track;
import com.rta.dignify.domain.User;
import com.rta.dignify.domain.UserDeviceToken;
import com.rta.dignify.dto.admin.ArtistIdBatch;
import com.rta.dignify.dto.admin.ArtistRequestItem;
import com.rta.dignify.dto.admin.GenreStat;
import com.rta.dignify.dto.admin.KoBatch;
import com.rta.dignify.dto.admin.PushTargets;
import com.rta.dignify.dto.admin.PushUserItem;
import com.rta.dignify.dto.feed.FeedItem;
import com.rta.dignify.dto.itunes.ItunesItem;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.ArtistRequestRepository;
import com.rta.dignify.repository.CurationSetRepository;
import com.rta.dignify.repository.CurationTrackRepository;
import com.rta.dignify.repository.PushLogRepository;
import com.rta.dignify.repository.TrackRepository;
import com.rta.dignify.repository.UserDeviceTokenRepository;
import com.rta.dignify.repository.UserRepository;
import com.rta.dignify.service.cron.ArtistIdBackfillService;
import com.rta.dignify.service.cron.KoEnrichmentBatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/// 어드민 화면(/internal/admin.html)이 쓰는 조회/편집. 전부 X-Cron-Secret으로만 막힌다.
@RequiredArgsConstructor
@Slf4j
@Service
public class AdminService {
    /// 로컬 잡과 같은 크기. iTunes lookup은 id를 한 번에 이만큼까지 받는다.
    private static final int LOOKUP_BATCH_SIZE = 190;

    private final CurationTrackRepository curationTrackRepository;
    private final TrackRepository trackRepository;
    private final ArtistRequestRepository artistRequestRepository;
    private final UserDeviceTokenRepository userDeviceTokenRepository;
    private final PushLogRepository pushLogRepository;
    private final UserRepository userRepository;
    private final ITunesAPIClient iTunesAPIClient;
    private final KoEnrichmentBatchService koEnrichmentBatchService;
    private final ArtistIdBackfillService artistIdBackfillService;
    private final CurationSetRepository curationSetRepository;
    private final GenreService genreService;

    @Transactional(readOnly = true)
    public List<FeedItem> getCurationSet() {
        return curationTrackRepository.findActiveOrdered().stream()
                .map(ct -> FeedItem.from(ct.getTrack(), false))
                .toList();
    }

    /// 받은 목록이 곧 세트다 — 여기 없는 곡은 전부 내려간다. 적은 순서대로 앞에 나온다.
    /// 부분 추가/삭제로 나누지 않는 이유는 화면이 항상 현재 세트를 통째로 들고 편집하기 때문이다.
    ///
    /// 곡이 있으면 `curation_sets`에 한 벌을 남긴다(Picks의 에디터 픽). **제목이 직전 세트와 같으면 그 행을 고친다** —
    /// 순서만 바로잡으려 다시 [적용]할 때마다 에디터 픽이 하나씩 늘면 안 된다. 비우기(내리기)는 기록하지 않는다.
    @Transactional
    public List<FeedItem> replaceCurationSet(String title, List<Long> trackIds) {
        String trimmedTitle = title == null ? "" : title.strip();
        if (!trackIds.isEmpty() && trimmedTitle.isEmpty()) {
            throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID, "세트 제목이 필요합니다(Picks 에디터 픽 제목).");
        }
        Map<Long, Track> tracks = trackRepository.findAllById(trackIds).stream()
                .collect(Collectors.toMap(Track::getId, Function.identity()));
        // 없는 id가 섞이면 통째로 막는다. 한 자리 틀린 id가 조용히 빠진 채 세트가 나가면 안 된다.
        if (!tracks.keySet().containsAll(trackIds)) {
            throw new BusinessException(ErrorCode.TRACK_NOT_FOUND);
        }

        Map<Long, CurationTrack> existing = curationTrackRepository.findAll().stream()
                .collect(Collectors.toMap(ct -> ct.getTrack().getId(), Function.identity()));
        existing.values().forEach(CurationTrack::deactivate);

        for (int i = 0; i < trackIds.size(); i++) {
            Long trackId = trackIds.get(i);
            int priority = trackIds.size() - i;
            CurationTrack curationTrack = existing.get(trackId);
            if (curationTrack != null) {
                curationTrack.activate(priority);
            } else {
                curationTrackRepository.save(CurationTrack.create(tracks.get(trackId), priority));
            }
        }
        if (!trackIds.isEmpty()) {
            curationSetRepository.findAllByOrderByPublishedAtDescIdDesc().stream().findFirst()
                    .filter(latest -> latest.getTitle().equals(trimmedTitle))
                    .ifPresentOrElse(latest -> latest.reviseTracks(List.copyOf(trackIds)),
                            () -> curationSetRepository.save(CurationSet.create(trimmedTitle, List.copyOf(trackIds), Instant.now())));
        }
        return getCurationSet();
    }

    @Transactional(readOnly = true)
    public String getLatestCurationTitle() {
        return curationSetRepository.findAllByOrderByPublishedAtDescIdDesc().stream().findFirst().map(CurationSet::getTitle).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<ArtistRequestItem> getPendingArtistRequests() {
        return artistRequestRepository.findByStatusWithUser(RequestStatus.PENDING).stream()
                .map(ar -> new ArtistRequestItem(ar.getId(), ar.getUser().getId(), ar.getArtistName(), ar.getUser().getNickname(), ar.getCreatedAt(),
                        trackRepository.countByIsActiveTrueAndArtistNameContainingIgnoreCase(ar.getArtistName())))
                .toList();
    }

    /// 동명이인이 있으면 사람이 골라야 한다. 후보를 그대로 넘기고 화면에서 고르게 한다.
    public List<ItunesItem> searchItunesArtists(String name) {
        return iTunesAPIClient.searchArtists(name.trim());
    }

    @Transactional(readOnly = true)
    public List<GenreStat> getGenreStats() {
        return trackRepository.countByGenre();
    }

    /// 2026-08~12에 13개로 접어 저장한 곡의 장르를 iTunes 원래 이름으로 되돌리는 한 배치(활성 곡만).
    /// 어떤 곡이 접혔는지 표시가 없어 전부 다시 물어본다. 커서는 화면이 들고 다닌다(artistId 백필과 같은 방식).
    public ArtistIdBatch unfoldGenreBatch(long after) {
        List<Track> tracks = trackRepository.findByIsActiveTrueAndIdGreaterThanOrderById(after, Limit.of(LOOKUP_BATCH_SIZE));
        if (tracks.isEmpty()) return new ArtistIdBatch(0, 0, after, 0);

        List<String> externalIds = tracks.stream().map(Track::getExternalId).toList();
        List<ItunesItem> items = new ArrayList<>(iTunesAPIClient.lookupSongsByTrackIds(externalIds));
        Set<String> found = items.stream().map(item -> String.valueOf(item.trackId())).collect(Collectors.toSet());
        List<String> missing = externalIds.stream().filter(id -> !found.contains(id)).toList();
        if (!missing.isEmpty()) items.addAll(iTunesAPIClient.lookupKrInEnglish(missing));

        int changed = genreService.applyItunesGenres(externalIds, items);
        long cursor = tracks.get(tracks.size() - 1).getId();
        return new ArtistIdBatch(tracks.size(), changed, cursor, trackRepository.countByIsActiveTrueAndIdGreaterThan(cursor));
    }

    /// 한글 로컬라이즈가 아직 안 붙은 트랙 수. 새로 수집한 곡은 ko_checked=false로 들어온다.
    @Transactional(readOnly = true)
    public long getKoPendingCount() {
        return trackRepository.countByKoCheckedFalse();
    }

    /// 한글 보강 한 배치. 로컬 잡(KoEnrichmentService)은 이걸 큐가 빌 때까지 스스로 반복하는데,
    /// Cloud Run은 요청이 끝나면 CPU를 뺏어서 그 방식이 안 통한다. 그래서 한 배치만 하고 돌려주고,
    /// 반복은 화면이 맡는다 — 매 호출이 정상 요청이라 스로틀링을 안 탄다.
    ///
    /// 트랜잭션을 걸지 않는다. iTunes 호출이 중간에 있고, 배치별 커밋은 안쪽 서비스가 각자 한다.
    ///
    /// artistId가 있으면 그 아티스트 곡만 집고 remaining도 그 아티스트 기준이다(어드민 [수집] 직후).
    public KoBatch enrichKoBatch(Long artistId) {
        List<String> externalIds = artistId == null
                ? koEnrichmentBatchService.peekUncheckedExternalIds(LOOKUP_BATCH_SIZE)
                : koEnrichmentBatchService.peekUncheckedExternalIds(artistId, LOOKUP_BATCH_SIZE);
        if (externalIds.isEmpty()) {
            return new KoBatch(0, 0, 0);
        }
        int matched = koEnrichmentBatchService.applyKo(externalIds, iTunesAPIClient.lookupKrByTrackIds(externalIds));
        long remaining = artistId == null
                ? koEnrichmentBatchService.countUnchecked()
                : koEnrichmentBatchService.countUnchecked(artistId);
        return new KoBatch(externalIds.size(), matched, remaining);
    }

    public long getArtistIdPendingCount() {
        return artistIdBackfillService.countMissing();
    }

    /// artistId 백필 한 배치. enrich-ko와 같은 이유로 한 배치만 하고 돌려준다(Cloud Run 스로틀링).
    ///
    /// ko와 달리 처리했다는 표시를 남기지 않는다 — iTunes에서 못 찾은 곡은 artistId가 계속 null이라
    /// 커서(after) 없이는 같은 배치를 무한히 다시 집는다. 커서는 화면이 들고 다닌다.
    /// 다시 돌리면 0부터 훑으며 못 찾았던 곡을 한 번 더 물어보는데, 그 수가 적어서 그냥 둔다.
    public ArtistIdBatch backfillArtistIdBatch(long after) {
        List<Track> tracks = artistIdBackfillService.peekMissing(after, LOOKUP_BATCH_SIZE);
        if (tracks.isEmpty()) {
            return new ArtistIdBatch(0, 0, after, artistIdBackfillService.countMissing());
        }

        List<String> externalIds = tracks.stream().map(Track::getExternalId).toList();
        long cursor = tracks.get(tracks.size() - 1).getId();
        List<ItunesItem> items = new ArrayList<>(iTunesAPIClient.lookupSongsByTrackIds(externalIds));
        // US에서 내려간 곡도 KR 스토어엔 남아 있는 경우가 많다(10-30 기준 미채움 활성 1,046곡 중 979곡).
        // artistId는 스토어와 무관하게 같으니 KR 결과로 채워도 된다.
        Set<String> found = items.stream().map(item -> String.valueOf(item.trackId())).collect(Collectors.toSet());
        List<String> missing = externalIds.stream().filter(id -> !found.contains(id)).toList();
        if (!missing.isEmpty()) {
            items.addAll(iTunesAPIClient.lookupKrByTrackIds(missing));
        }
        int matched = artistIdBackfillService.applyArtistIds(externalIds, items);

        return new ArtistIdBatch(tracks.size(), matched, cursor, artistIdBackfillService.countMissing());
    }

    @Transactional(readOnly = true)
    public PushTargets getPushTargets() {
        List<UserDeviceToken> tokens = userDeviceTokenRepository.findAllWithUser();

        List<PushUserItem> users = tokens.stream()
                .collect(Collectors.groupingBy(t -> t.getUser().getId(), LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(userTokens -> new PushUserItem(
                        userTokens.get(0).getUser().getId(),
                        userTokens.get(0).getUser().getNickname(),
                        userTokens.size(),
                        userTokens.stream().map(UserDeviceToken::getAppBuild).filter(Objects::nonNull).distinct().sorted().toList(),
                        userTokens.stream().map(UserDeviceToken::getTimeZone).filter(Objects::nonNull).distinct().sorted().toList(),
                        adConsentLabel(userTokens.get(0).getUser())))
                .toList();

        // 최신 빌드부터. 빌드 미확인(null)은 맨 뒤 — MIN_BUILD를 걸면 통째로 빠지는 무리라 따로 보여야 한다.
        List<PushTargets.BuildStat> builds = tokens.stream()
                .collect(Collectors.groupingBy(t -> Optional.ofNullable(t.getAppBuild()), Collectors.counting()))
                .entrySet().stream()
                .map(e -> new PushTargets.BuildStat(e.getKey().orElse(null), e.getValue().intValue()))
                .sorted(Comparator.comparing(PushTargets.BuildStat::build, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();

        return new PushTargets(users, builds);
    }

    static String adConsentLabel(User u) {
        if (u.getAdPushConsentAt() == null) return "미응답";
        String night = u.getAdPushNightConsent() == null ? "미응답" : u.getAdPushNightConsent() ? "동의" : "거부";
        return (Boolean.TRUE.equals(u.getAdPushConsent()) ? "동의" : "거부") + " · 야간 " + night;
    }

    /// 광고성 동의를 미응답으로 되돌린다(TestFlight 테스터 전용). 동의 이력을 지우므로 누가 언제 했는지 로그를 남긴다.
    @Transactional
    public String resetAdPushConsent(Long userId) {
        User user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        log.warn("[admin] 광고성 동의 초기화 uid={} 이전={} consentAt={} nightAt={}", userId, adConsentLabel(user),
                user.getAdPushConsentAt(), user.getAdPushNightConsentAt());
        user.resetAdPushConsent();
        return adConsentLabel(user);
    }

    @Transactional(readOnly = true)
    public List<PushLog> getPushLogs() {
        return pushLogRepository.findAllByOrderByIdDesc();
    }
}
