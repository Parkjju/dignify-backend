package com.rta.dignify.dto.pick;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/// `description`·`coverPhotoId`는 1.4.0부터(선택). 구버전 앱은 안 보내 null이다.
/// 커버는 URL이 아니라 「내 사진」 id로 받는다 — 아무 URL이나 커버로 걸 수 없게.
public record PickCreate(@Size(max = 120) String title, @NotNull @Size(min = 1, max = 30) List<Long> trackIds, String description, Long coverPhotoId) {
    public PickCreate(String title, List<Long> trackIds) {
        this(title, trackIds, null, null);
    }
}
