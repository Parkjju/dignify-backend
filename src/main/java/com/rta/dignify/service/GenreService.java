package com.rta.dignify.service;

import com.rta.dignify.domain.Genre;
import com.rta.dignify.domain.Track;
import com.rta.dignify.dto.genre.GenreListResponse;
import com.rta.dignify.dto.genre.GenreResponse;
import com.rta.dignify.dto.itunes.ItunesItem;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.GenreRepository;
import com.rta.dignify.repository.TrackRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RequiredArgsConstructor
@Service
public class GenreService {
    /// iTunes가 장르를 안 준 곡에 붙이는 이름. iTunes 장르 트리의 최상위 이름이다.
    static final String NO_GENRE = "Music";

    private final GenreRepository genreRepository;
    private final TrackRepository trackRepository;

    @Transactional(readOnly = true)
    public GenreListResponse getGenreList() {
        List<Genre> genres = genreRepository.findGenresWithActiveTracks();
        List<GenreResponse> genreResponses = genres.stream()
                .map(GenreResponse::from)
                .toList();

        return new GenreListResponse(genreResponses);
    }

    /// iTunes 장르명 그대로의 장르. 처음 보는 이름이면 만든다. 접거나 버리지 않는다(피드는 무드로 정렬하고 장르를 안 읽는다).
    /// 별도 트랜잭션인 이유: 곡 저장(`TrackSaveService`)이 REQUIRES_NEW라, 바깥에서 만들고 커밋 안 한 장르는 안 보여 FK가 깨진다.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Genre findOrCreate(String itunesGenreName) {
        return resolve(itunesGenreName);
    }

    private Genre resolve(String itunesGenreName) {
        String name = itunesGenreName == null || itunesGenreName.isBlank() ? NO_GENRE : itunesGenreName.strip();
        return genreRepository.findByGenreNameEn(name).orElseGet(() -> {
            genreRepository.insertIfAbsent(name);
            return genreRepository.findByGenreNameEn(name).orElseThrow(() -> new BusinessException(ErrorCode.GENRE_NOT_FOUND));
        });
    }

    /// 13개로 접어 저장했던 곡을 iTunes 원래 장르로 되돌린다. 바뀐 곡 수를 돌려준다.
    /// 조회되지 않거나 장르가 안 온 곡은 지금 장르를 그대로 둔다.
    @Transactional
    public int applyItunesGenres(List<String> externalIds, List<ItunesItem> items) {
        Map<String, String> names = new HashMap<>();
        for (ItunesItem item : items) {
            if (item.primaryGenreName() != null) names.putIfAbsent(String.valueOf(item.trackId()), item.primaryGenreName());
        }
        Map<String, Genre> genres = new HashMap<>();
        int changed = 0;
        for (Track track : trackRepository.findByExternalIdIn(externalIds)) {
            String name = names.get(track.getExternalId());
            if (name == null) continue;
            Genre genre = genres.computeIfAbsent(name, this::resolve);
            if (!genre.getId().equals(track.getGenre().getId())) {
                track.changeGenre(genre);
                changed++;
            }
        }
        if (changed > 0) trackRepository.syncVectorGenres(externalIds);
        return changed;
    }
}
