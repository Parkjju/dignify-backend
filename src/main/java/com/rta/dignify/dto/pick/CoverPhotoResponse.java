package com.rta.dignify.dto.pick;

/// 「내 사진」 한 칸. 픽을 올릴 때 `POST /picks`의 `coverPhotoId`로 이 id를 보낸다(URL은 안 받는다).
public record CoverPhotoResponse(Long id, String url) {
}
