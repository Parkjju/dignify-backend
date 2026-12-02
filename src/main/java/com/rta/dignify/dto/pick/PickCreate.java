package com.rta.dignify.dto.pick;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/// `description`은 1.4.0부터(선택). 구버전 앱은 안 보내 null이다.
public record PickCreate(@Size(max = 120) String title, @NotNull @Size(min = 1, max = 30) List<Long> trackIds, String description) {
    public PickCreate(String title, List<Long> trackIds) {
        this(title, trackIds, null);
    }
}
