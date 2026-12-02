package com.rta.dignify.client.google;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// 픽 커버 사진의 GCS 저장과 Cloud Vision SafeSearch(`TODO.md` P1-d 5).
///
/// 인증은 Cloud Run 서비스 계정(ADC)이다 — 키 파일 없음. 로컬엔 ADC가 없을 수 있어 **처음 쓸 때** 만든다(기동은 막지 않는다).
/// GCS 클라이언트는 firebase-admin이 끌고 오는 google-cloud-storage를 그대로 쓴다. Vision은 SDK(gRPC 묶음) 대신 REST 한 번.
@Slf4j
@Component
public class CoverPhotoGateway {

    /// ponytail: 차단 기준. Google 권장 해석대로 LIKELY 이상을 「그렇다」로 본다. racy(선정적)는 앨범 아트에도 흔해 VERY_LIKELY만 막는다.
    /// 오탐·미탐 신고가 쌓이면 이 표만 고친다.
    private static final Set<String> LIKELY_OR_ABOVE = Set.of("LIKELY", "VERY_LIKELY");

    private final String bucket;
    private final RestClient vision = RestClient.create("https://vision.googleapis.com");
    private volatile Storage storage;
    private volatile GoogleCredentials credentials;

    public CoverPhotoGateway(@Value("${pick.cover.bucket:dignify-pick-covers}") String bucket) {
        this.bucket = bucket;
    }

    /// @return 앱이 바로 띄울 공개 URL(버킷이 allUsers 읽기)
    public String upload(String objectName, byte[] jpeg) {
        storage().create(BlobInfo.newBuilder(BlobId.of(bucket, objectName)).setContentType("image/jpeg")
                // 객체 이름이 UUID라 내용이 안 바뀐다 — 길게 캐시해도 된다.
                .setCacheControl("public, max-age=31536000, immutable").build(), jpeg);
        return "https://storage.googleapis.com/" + bucket + "/" + objectName;
    }

    public void delete(String objectName) {
        storage().delete(BlobId.of(bucket, objectName));
    }

    /// @return 커버로 써도 되면 true. 호출 실패는 예외로 올린다(통과로 치지 않는다).
    public boolean isSafe(String objectName) {
        JsonNode res = vision.post().uri("/v1/images:annotate")
                .header("Authorization", "Bearer " + accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("requests", List.of(Map.of(
                        "image", Map.of("source", Map.of("imageUri", "gs://" + bucket + "/" + objectName)),
                        "features", List.of(Map.of("type", "SAFE_SEARCH_DETECTION"))))))
                .retrieve().body(JsonNode.class);
        JsonNode r = res == null ? null : res.path("responses").path(0);
        if (r == null || r.has("error") || !r.has("safeSearchAnnotation")) {
            throw new IllegalStateException("Vision SafeSearch 응답 이상: " + res);
        }
        JsonNode s = r.get("safeSearchAnnotation");
        boolean blocked = LIKELY_OR_ABOVE.contains(s.path("adult").asText())
                || LIKELY_OR_ABOVE.contains(s.path("violence").asText())
                || "VERY_LIKELY".equals(s.path("racy").asText());
        log.info("[cover] safesearch {} adult={} violence={} racy={} → {}", objectName,
                s.path("adult").asText(), s.path("violence").asText(), s.path("racy").asText(), blocked ? "BLOCKED" : "PASSED");
        return !blocked;
    }

    private Storage storage() {
        if (storage == null) {
            synchronized (this) {
                if (storage == null) storage = StorageOptions.getDefaultInstance().getService();
            }
        }
        return storage;
    }

    private String accessToken() {
        try {
            if (credentials == null) {
                synchronized (this) {
                    if (credentials == null) {
                        credentials = GoogleCredentials.getApplicationDefault().createScoped("https://www.googleapis.com/auth/cloud-platform");
                    }
                }
            }
            credentials.refreshIfExpired();
            return credentials.getAccessToken().getTokenValue();
        } catch (IOException e) {
            throw new IllegalStateException("ADC 토큰을 못 얻었다", e);
        }
    }
}
