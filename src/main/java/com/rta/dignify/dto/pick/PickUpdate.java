package com.rta.dignify.dto.pick;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/// 픽을 통째로 바꾼다 — 키가 없으면 null이고, null이면 지운다(소개를 비우면 앱은 키를 안 보낸다).
/// `trackIds`는 순서만 바꾼다. `keepCover`: 걸려 있는 커버를 그대로 둔다(앱은 걸린 사진의 id를 모른다).
public record PickUpdate(@Size(max = 120) String title, @NotNull @Size(min = 1, max = 30) List<Long> trackIds, String description, Long coverPhotoId, Long coverTrackId, boolean keepCover) {
    @AssertTrue
    public boolean isCoverValid() {
        if (keepCover) return coverPhotoId == null && coverTrackId == null;
        return coverTrackId == null || (coverPhotoId == null && trackIds != null && trackIds.contains(coverTrackId));
    }
}
