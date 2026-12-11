package com.rta.dignify.dto.pick;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/// `description`·`coverPhotoId`·`coverTrackId`는 1.4.0부터(선택). 구버전 앱은 안 보내 null이다.
/// 커버는 URL이 아니라 「내 사진」 id나 고른 곡 id로 받는다 — 아무 URL이나 커버로 걸 수 없게. 둘 다 null이면 첫 곡을 따라간다.
public record PickCreate(@Size(max = 120) String title, @NotNull @Size(min = 1, max = 30) List<Long> trackIds, String description, Long coverPhotoId, Long coverTrackId) {
    public PickCreate(String title, List<Long> trackIds) {
        this(title, trackIds, null, null, null);
    }

    /// 서비스가 아니라 여기서 막는다 — 컨트롤러가 사진 검수(Vision)를 부르기 전에 400이 나가야 한다.
    @AssertTrue
    public boolean isCoverValid() {
        return coverTrackId == null || (coverPhotoId == null && trackIds != null && trackIds.contains(coverTrackId));
    }
}
