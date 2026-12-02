package com.rta.dignify.dto.pick;

import com.rta.dignify.dto.feed.FeedItem;

import java.util.List;

/// 픽 상세(진입해도 재생 수를 안 센다 — 재생은 기존 `GET /picks/{id}`가 센다).
/// `genres`는 전부, `tracks`는 재생 순서, `otherCount`는 아래 「다른 픽」 줄의 전체 개수(유저 픽은 3개 이상일 때만 전체보기).
public record PickDetail(PickCard pick, List<String> genres, List<FeedItem> tracks, long otherCount) {
}
