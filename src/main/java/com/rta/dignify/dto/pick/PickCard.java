package com.rta.dignify.dto.pick;

import java.time.Instant;
import java.util.List;

/// Picks 1.4.0 카드 한 장(`TODO.md` P1-d). 유저 픽·에디터 픽·주간 추천이 같은 모양으로 나간다.
///
/// - `kind`: `user` / `editor` / `weekly`. **id는 kind마다 따로 매긴다** — 앱은 `kind + id`로 구분할 것.
///   상세는 `GET /picks/{kind}/{id}`, 🔥는 `user`만(`PUT /picks/{id}/reaction`).
/// - `title`: 주간 추천은 null — 카드 제목 문구가 미정이라 앱이 `publishedAt`으로 만든다.
/// - `nickname`: 에디터·주간은 null(앱이 `Dignify`).
/// - `genres`: 픽 곡 장르 개수 내림차순 최대 2(동수면 앞 곡 장르 먼저). 상세는 `PickDetail.genres`가 전부.
/// - `fireCount`: 반응 수(구버전 이모지 반응 포함). `myFire`: 내가 반응했나.
/// - `reason`: 메인 1번·1번 전체보기에서만. `weekly`/`editor`/`track`/`artist`/`genre`/`none`/`fire` — PostHog 속성용, 화면엔 안 보임.
/// - `round`: 1번 전체보기에서만. 같은 순서를 몇 바퀴째 반복하는지(0부터) — 리스트 id = `kind + id + round`.
public record PickCard(
        String kind,
        Long id,
        String title,
        String nickname,
        boolean isMine,
        Instant publishedAt,
        int trackCount,
        List<String> genres,
        String coverUrl,
        String description,
        long fireCount,
        boolean myFire,
        String reason,
        Integer round
) {
    public PickCard withRanking(String reason, Integer round) {
        return new PickCard(kind, id, title, nickname, isMine, publishedAt, trackCount, genres, coverUrl, description, fireCount, myFire, reason, round);
    }
}
