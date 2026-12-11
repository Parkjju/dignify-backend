package com.rta.dignify.controller;

import com.rta.dignify.client.google.CoverPhotoGateway;
import com.rta.dignify.domain.*;
import com.rta.dignify.global.jwt.JwtProvider;
import com.rta.dignify.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/// 앱이 HTTP 상태·에러코드로 분기하는 계약(`TODO.md` P1-g). 저장 규칙은 PickServiceTest에서 본다.
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PickControllerTest {

    @MockitoBean CoverPhotoGateway gateway;
    @Autowired MockMvc mockMvc;
    @Autowired JwtProvider jwtProvider;
    @Autowired UserRepository userRepository;
    @Autowired GenreRepository genreRepository;
    @Autowired TrackRepository trackRepository;
    @Autowired PickRepository pickRepository;
    @Autowired PickTrackRepository pickTrackRepository;
    @Autowired CurationSetRepository curationSetRepository;

    User me;
    Track a, b;
    Pick pick;

    @BeforeEach
    void setUp() {
        me = userRepository.save(User.create("me@dignify.app", "me"));
        Genre genre = genreRepository.save(Genre.create("Rock", "락"));
        a = track("a", genre);
        b = track("b", genre);
        pick = pickRepository.save(Pick.create(me, "픽", false));
        pickTrackRepository.save(PickTrack.create(pick, a, 0));
        pickTrackRepository.save(PickTrack.create(pick, b, 1));
    }

    private Track track(String id, Genre genre) {
        return trackRepository.save(Track.create("ext-" + id, "A", "Al", "T" + id, "https://p/" + id, "https://v/" + id,
                "https://art/" + id, Instant.now(), genre, "KR", "ITUNES"));
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String json) {
        return request.header("Authorization", "Bearer " + jwtProvider.generateAccessToken(me.getId()))
                .contentType(MediaType.APPLICATION_JSON).content(json);
    }

    @Test
    @DisplayName("공유 링크: 로그인 없이 유저·에디터 픽 상세가 열리고, 지운 픽·없는 픽은 404 PICK_DOES_NOT_EXIST")
    void sharedLinkWithoutLogin() throws Exception {
        CurationSet set = curationSetRepository.save(CurationSet.create("세트", List.of(a.getId()), Instant.now()));
        mockMvc.perform(get("/picks/user/" + pick.getId())).andExpect(status().isOk()).andExpect(jsonPath("$.pick.kind").value("user"));
        mockMvc.perform(get("/picks/editor/" + set.getId())).andExpect(status().isOk()).andExpect(jsonPath("$.pick.kind").value("editor"));

        pick.delete();
        for (String path : List.of("/picks/user/" + pick.getId(), "/picks/user/999999999", "/picks/editor/999999999")) {
            mockMvc.perform(get(path)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PICK_DOES_NOT_EXIST"));
        }
    }

    @Test
    @DisplayName("픽 수정은 204, 로그인이 없으면 401")
    void update() throws Exception {
        String body = "{\"title\":\"새 제목\",\"trackIds\":[%d,%d],\"coverTrackId\":%d}".formatted(b.getId(), a.getId(), a.getId());
        mockMvc.perform(put("/picks/" + pick.getId()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mockMvc.perform(as(put("/picks/" + pick.getId()), body)).andExpect(status().isNoContent());

        mockMvc.perform(get("/picks/user/" + pick.getId()))
                .andExpect(jsonPath("$.pick.title").value("새 제목"))
                .andExpect(jsonPath("$.pick.coverUrl").value("https://art/a"))
                .andExpect(jsonPath("$.tracks[0].trackId").value(b.getId()));
    }

    @Test
    @DisplayName("커버 조합이 틀리면 사진 검수를 부르기 전에 400, coverTrackId 없는 옛 요청은 그대로 201")
    void coverCombination() throws Exception {
        String ids = "\"trackIds\":[%d]".formatted(a.getId());
        for (String bad : List.of(
                "{" + ids + ",\"coverPhotoId\":1,\"coverTrackId\":" + a.getId() + "}",
                "{" + ids + ",\"coverTrackId\":" + b.getId() + "}")) {
            mockMvc.perform(as(post("/picks"), bad)).andExpect(status().isBadRequest());
            mockMvc.perform(as(put("/picks/" + pick.getId()), bad)).andExpect(status().isBadRequest());
        }
        mockMvc.perform(as(put("/picks/" + pick.getId()), "{" + ids + ",\"keepCover\":true,\"coverPhotoId\":1}")).andExpect(status().isBadRequest());
        verifyNoInteractions(gateway);

        mockMvc.perform(as(post("/picks"), "{\"title\":\"옛 앱\"," + ids + "}")).andExpect(status().isCreated());
        assertThat(pickRepository.findActiveByUserId(me.getId())).hasSize(2);
    }
}
