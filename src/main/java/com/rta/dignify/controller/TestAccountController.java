package com.rta.dignify.controller;

import com.rta.dignify.global.security.InternalSecrets;
import com.rta.dignify.service.TestAccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/// 어드민 「테스트 계정」 탭. 테스터 키로도 열리는 건 목록·데이터 조회·켜고 끄기뿐이고,
/// 계정 찾기(전체 유저)와 테스트 계정 지정은 어드민 키만 된다.
@RestController
@RequestMapping("/internal/test-accounts")
@RequiredArgsConstructor
public class TestAccountController {

    private final TestAccountService service;
    private final InternalSecrets internalSecrets;

    public record Toggle(String kind, List<Long> ids, boolean on) {}

    /// 화면이 처음 부른다 — admin이 false면 테스터 화면(이 탭만).
    @GetMapping
    public Map<String, Object> list(@RequestHeader("X-Cron-Secret") String secret) {
        boolean admin = internalSecrets.verifyTester(secret);
        return Map.of("admin", admin, "accounts", service.testAccounts());
    }

    @GetMapping("/search")
    public List<Map<String, Object>> search(@RequestHeader("X-Cron-Secret") String secret, @RequestParam String q) {
        internalSecrets.verifyAdmin(secret);
        return service.search(q);
    }

    @PutMapping("/{userId}")
    public void mark(@RequestHeader("X-Cron-Secret") String secret, @PathVariable long userId, @RequestParam boolean on) {
        internalSecrets.verifyAdmin(secret);
        service.mark(userId, on, "admin");
    }

    @GetMapping("/{userId}/data")
    public Map<String, List<TestAccountService.Item>> data(@RequestHeader("X-Cron-Secret") String secret, @PathVariable long userId) {
        internalSecrets.verifyTester(secret);
        return service.data(userId);
    }

    @PostMapping("/{userId}/data")
    public TestAccountService.Result toggle(@RequestHeader("X-Cron-Secret") String secret, @PathVariable long userId,
                                            @RequestBody Toggle req) {
        String who = internalSecrets.verifyTester(secret) ? "admin" : "tester";
        return service.toggle(userId, req.kind(), req.ids(), req.on(), who);
    }
}
