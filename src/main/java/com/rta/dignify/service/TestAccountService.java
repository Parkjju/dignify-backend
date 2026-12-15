package com.rta.dignify.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/// 어드민 「테스트 계정」: 테스트 계정의 데이터를 끄고 켠다(TODO P2-i).
///
/// 끄기 = 원래 행을 `test_archive`로 옮긴다(DELETE … RETURNING → to_jsonb). 켜기 = 같은 id로 되돌린다.
/// 앱이 읽는 쿼리는 하나도 안 고친다 — 끈 행은 원래 테이블에 없으니 어디서도 안 보인다.
/// users 칸(닉네임 등)은 바꾸기 전 값을 담아 두고, 켤 때 그 값으로 되돌린다.
@Slf4j
@Service
@RequiredArgsConstructor
public class TestAccountService {

    private final JdbcTemplate jdbc;
    private static final ObjectMapper om = new ObjectMapper();

    /// 원래 테이블 하나. idCol = 항목 id와 맞출 컬럼, restoreIf = 되돌릴 때 FK 대상이 아직 있는지(r = 되돌릴 행).
    record Part(String tbl, String idCol, String restoreIf) {}

    /// 행 항목. parts는 끄는 순서(딸린 것 먼저), 켤 때는 거꾸로. owned = 이 유저의 항목 id만 고르는 SQL.
    record RowKind(String owned, List<Part> parts) {}

    private static final String TRACK_OK = "EXISTS (SELECT 1 FROM tracks t WHERE t.track_id = r.track_id)";
    private static final String USER_OK = "EXISTS (SELECT 1 FROM users u WHERE u.user_id = r.user_id)";
    private static final String PICK_OK = "EXISTS (SELECT 1 FROM picks p WHERE p.pick_id = r.pick_id)";

    static final Map<String, RowKind> ROWS = new LinkedHashMap<>();
    static {
        ROWS.put("hype", new RowKind("SELECT user_hype_track_id FROM users_hype_tracks WHERE user_id = ?",
                List.of(new Part("users_hype_tracks", "user_hype_track_id", TRACK_OK))));
        ROWS.put("listen", new RowKind("SELECT listened_track_id FROM listened_tracks WHERE user_id = ?",
                List.of(new Part("listened_tracks", "listened_track_id", TRACK_OK))));
        // 픽을 끄면 남이 누른 🔥·신고도 같이 옮긴다 — 안 옮기면 pick FK의 CASCADE로 영구 삭제된다.
        // 앱에서 지운 픽(is_deleted)은 대상이 아니다: 여기서 켜서 살리면 안 된다.
        ROWS.put("pick", new RowKind("SELECT pick_id FROM picks WHERE user_id = ? AND NOT is_deleted",
                List.of(new Part("pick_reactions", "pick_id", USER_OK),
                        new Part("reports", "pick_id", USER_OK),
                        new Part("pick_tracks", "pick_id", TRACK_OK),
                        new Part("picks", "pick_id", "TRUE"))));
        ROWS.put("reaction", new RowKind("SELECT pick_reaction_id FROM pick_reactions WHERE user_id = ?",
                List.of(new Part("pick_reactions", "pick_reaction_id", PICK_OK))));
        ROWS.put("genre", new RowKind("SELECT user_genre_id FROM user_genres WHERE user_id = ?",
                List.of(new Part("user_genres", "user_genre_id", "EXISTS (SELECT 1 FROM genres g WHERE g.genre_id = r.genre_id)"))));
    }

    /// users 칸 항목. cols = 담아 둘 컬럼, off = 끌 때의 SET 절.
    record FieldKind(String label, List<String> cols, String off) {}

    static final Map<String, FieldKind> FIELDS = new LinkedHashMap<>();
    static {
        FIELDS.put("onboarding", new FieldKind("온보딩 완료", List.of("is_onboarding_complete"), "is_onboarding_complete = false"));
        FIELDS.put("ad_consent", new FieldKind("광고성 알림 동의",
                List.of("ad_push_consent", "ad_push_consent_at", "ad_push_night_consent", "ad_push_night_consent_at"),
                "ad_push_consent = false, ad_push_consent_at = NULL, ad_push_night_consent = NULL, ad_push_night_consent_at = NULL"));
        FIELDS.put("nickname", new FieldKind("닉네임", List.of("nickname"),
                "nickname = 'digger_' || substr(md5(random()::text), 1, 8)"));
        FIELDS.put("feed_state", new FieldKind("피드 위치", List.of("feed_state"), "feed_state = NULL"));
    }

    /// 화면 목록. live = 지금 있는 행(켜짐), 보관소 = 꺼짐.
    private static final Map<String, String> LIST_SQL = Map.of(
            "hype", """
                    SELECT h.user_hype_track_id id, t.track_name || ' — ' || t.artist_name label, true "on", h.created_at at
                    FROM users_hype_tracks h JOIN tracks t ON t.track_id = h.track_id WHERE h.user_id = ?
                    UNION ALL
                    SELECT a.item_id, COALESCE(t.track_name || ' — ' || t.artist_name, '(지워진 곡)'), false, (a.data->>'created_at')::timestamptz
                    FROM test_archive a LEFT JOIN tracks t ON t.track_id = (a.data->>'track_id')::bigint
                    WHERE a.user_id = ? AND a.kind = 'hype'
                    ORDER BY at DESC""",
            "listen", """
                    SELECT l.listened_track_id id, t.track_name || ' — ' || t.artist_name label, true "on", l.created_at at
                    FROM listened_tracks l JOIN tracks t ON t.track_id = l.track_id WHERE l.user_id = ?
                    UNION ALL
                    SELECT a.item_id, COALESCE(t.track_name || ' — ' || t.artist_name, '(지워진 곡)'), false, (a.data->>'created_at')::timestamptz
                    FROM test_archive a LEFT JOIN tracks t ON t.track_id = (a.data->>'track_id')::bigint
                    WHERE a.user_id = ? AND a.kind = 'listen'
                    ORDER BY at DESC""",
            "pick", """
                    SELECT p.pick_id id, COALESCE(p.title, '(제목 없음)')
                           || ' · ' || (SELECT count(*) FROM pick_tracks x WHERE x.pick_id = p.pick_id) || '곡'
                           || ' · 🔥' || (SELECT count(*) FROM pick_reactions x WHERE x.pick_id = p.pick_id) label,
                           true "on", p.created_at at
                    FROM picks p WHERE p.user_id = ? AND NOT p.is_deleted
                    UNION ALL
                    SELECT a.item_id, COALESCE(a.data->>'title', '(제목 없음)')
                           || ' · ' || (SELECT count(*) FROM test_archive x WHERE x.item_id = a.item_id AND x.kind = 'pick' AND x.tbl = 'pick_tracks') || '곡'
                           || ' · 🔥' || (SELECT count(*) FROM test_archive x WHERE x.item_id = a.item_id AND x.kind = 'pick' AND x.tbl = 'pick_reactions'),
                           false, (a.data->>'created_at')::timestamptz
                    FROM test_archive a WHERE a.user_id = ? AND a.kind = 'pick' AND a.tbl = 'picks'
                    ORDER BY at DESC""",
            "reaction", """
                    SELECT r.pick_reaction_id id, COALESCE(p.title, '(제목 없음)') || ' — ' || u.nickname label, true "on", r.created_at at
                    FROM pick_reactions r JOIN picks p ON p.pick_id = r.pick_id JOIN users u ON u.user_id = p.user_id WHERE r.user_id = ?
                    UNION ALL
                    SELECT a.item_id, COALESCE(p.title || ' — ' || u.nickname, '(지워진 픽)'), false, (a.data->>'created_at')::timestamptz
                    FROM test_archive a LEFT JOIN picks p ON p.pick_id = (a.data->>'pick_id')::bigint LEFT JOIN users u ON u.user_id = p.user_id
                    WHERE a.user_id = ? AND a.kind = 'reaction'
                    ORDER BY at DESC""",
            "genre", """
                    SELECT ug.user_genre_id id, g.genre_name_ko label, true "on", ug.created_at at
                    FROM user_genres ug JOIN genres g ON g.genre_id = ug.genre_id WHERE ug.user_id = ?
                    UNION ALL
                    SELECT a.item_id, COALESCE(g.genre_name_ko, '(지워진 장르)'), false, (a.data->>'created_at')::timestamptz
                    FROM test_archive a LEFT JOIN genres g ON g.genre_id = (a.data->>'genre_id')::bigint
                    WHERE a.user_id = ? AND a.kind = 'genre'
                    ORDER BY at DESC""");

    public record Item(Long id, String label, boolean on) {}

    public record Result(int changed, int skipped) {}

    /// 테스트 계정 목록(테스터 화면의 계정 고르기).
    public List<Map<String, Object>> testAccounts() {
        return jdbc.queryForList("""
                SELECT user_id "userId", nickname, email FROM users
                WHERE is_test_account AND deleted_at IS NULL ORDER BY user_id""");
    }

    /// 어드민 전용 — 전체 유저에서 찾는다(닉네임 부분 일치·id·이메일).
    public List<Map<String, Object>> search(String q) {
        String like = "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.queryForList("""
                SELECT user_id "userId", nickname, email, is_test_account "testAccount" FROM users
                WHERE deleted_at IS NULL AND (nickname ILIKE ? OR email ILIKE ? OR user_id::text = ?)
                ORDER BY user_id LIMIT 30""", like, like, q.trim());
    }

    /// 어드민 전용. 꺼 둔 데이터가 남았으면 해제를 막는다 — 해제하면 아무도 다시 켤 수 없게 된다.
    @Transactional
    public void mark(long userId, boolean on, String who) {
        if (!on && count("SELECT count(*) FROM test_archive WHERE user_id = ?", userId) > 0) {
            throw new BusinessException(ErrorCode.TEST_ARCHIVE_NOT_EMPTY);
        }
        if (jdbc.update("UPDATE users SET is_test_account = ? WHERE user_id = ?", on, userId) == 0) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        log.info("[test-account] {} user={} test_account={}", who, userId, on);
    }

    public Map<String, List<Item>> data(long userId) {
        requireTest(userId);
        Map<String, List<Item>> out = new LinkedHashMap<>();
        for (String kind : ROWS.keySet()) {
            out.put(kind, jdbc.query(LIST_SQL.get(kind),
                    (rs, i) -> new Item(rs.getLong("id"), rs.getString("label"), rs.getBoolean("on")), userId, userId));
        }
        JsonNode now = userRow(userId);
        for (var e : FIELDS.entrySet()) {
            JsonNode saved = archivedField(userId, e.getKey());
            boolean off = saved != null && !saved.equals(pick(now, e.getValue().cols()));
            JsonNode shown = off ? saved : now;
            out.put(e.getKey(), List.of(new Item(null, e.getValue().label() + ": " + summary(shown, e.getValue().cols()), !off)));
        }
        return out;
    }

    /// ids = 행 항목의 원래 id(켜고 끄는 방향 모두). users 칸 항목은 ids를 안 본다.
    @Transactional
    public Result toggle(long userId, String kind, List<Long> ids, boolean on, String who) {
        requireTest(userId);
        Result r;
        if (FIELDS.containsKey(kind)) r = on ? fieldOn(userId, kind) : fieldOff(userId, kind);
        else if (ROWS.containsKey(kind)) {
            if (ids == null || ids.isEmpty()) throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
            r = on ? rowsOn(userId, kind, ids) : rowsOff(userId, kind, ids);
            // 좋아요가 바뀌면 추천 기준이 바뀐다 — 피드 위치를 처음으로(켜고 끌 때 둘 다).
            if (kind.equals("hype") && r.changed() > 0) jdbc.update("UPDATE users SET feed_state = NULL WHERE user_id = ?", userId);
        } else throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID);
        log.info("[test-account] {} user={} kind={} on={} ids={} changed={} skipped={}", who, userId, kind, on, ids, r.changed(), r.skipped());
        return r;
    }

    /// 계정 삭제 때 보관소도 지운다(개인정보). 탈퇴는 소프트 삭제라 FK CASCADE가 안 걸린다.
    public void purge(long userId) {
        jdbc.update("DELETE FROM test_archive WHERE user_id = ?", userId);
    }

    private Result rowsOff(long userId, String kind, List<Long> ids) {
        RowKind k = ROWS.get(kind);
        Long[] owned = jdbc.queryForList("SELECT id FROM (" + k.owned() + ") s(id) WHERE id = ANY(?)", Long.class,
                userId, ids.toArray(Long[]::new)).toArray(Long[]::new);
        if (owned.length == 0) return new Result(0, ids.size());
        for (Part p : k.parts()) {
            jdbc.update("WITH m AS (DELETE FROM " + p.tbl() + " WHERE " + p.idCol() + " = ANY(?) RETURNING *) "
                    + "INSERT INTO test_archive (user_id, kind, item_id, tbl, data) "
                    + "SELECT ?, ?, m." + p.idCol() + ", ?, to_jsonb(m) FROM m", owned, userId, kind, p.tbl());
        }
        return new Result(owned.length, ids.size() - owned.length);
    }

    /// 끈 사이에 같은 곡을 다시 좋아요 했으면 유니크에 걸린다 — ON CONFLICT로 건너뛰고 센다.
    /// 건너뛴 항목도 보관소에서는 지운다(같은 것이 이미 켜져 있다).
    private Result rowsOn(long userId, String kind, List<Long> ids) {
        RowKind k = ROWS.get(kind);
        Long[] idArr = ids.toArray(Long[]::new);
        Part main = k.parts().getLast();
        int changed = 0, skipped = 0;
        for (Part p : k.parts().reversed()) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT item_id, data::text AS data FROM test_archive WHERE user_id = ? AND kind = ? AND tbl = ? AND item_id = ANY(?) ORDER BY id",
                    userId, kind, p.tbl(), idArr);
            for (var row : rows) {
                int n = jdbc.update("INSERT INTO " + p.tbl() + " SELECT r.* FROM jsonb_populate_record(NULL::" + p.tbl()
                        + ", ?::jsonb) r WHERE " + p.restoreIf() + " ON CONFLICT DO NOTHING", row.get("data"));
                if (p == main) { if (n == 1) changed++; else skipped++; }
            }
        }
        jdbc.update("DELETE FROM test_archive WHERE user_id = ? AND kind = ? AND item_id = ANY(?)", userId, kind, idArr);
        return new Result(changed, skipped);
    }

    private Result fieldOff(long userId, String kind) {
        FieldKind f = FIELDS.get(kind);
        JsonNode now = pick(userRow(userId), f.cols());
        JsonNode saved = archivedField(userId, kind);
        // 이미 꺼져 있으면(담아 둔 값과 지금 값이 다르면) 다시 담지 않는다 — 담으면 원래 값을 잃는다.
        if (saved != null && !saved.equals(now)) return new Result(0, 1);
        jdbc.update("DELETE FROM test_archive WHERE user_id = ? AND kind = ?", userId, kind);
        jdbc.update("INSERT INTO test_archive (user_id, kind, tbl, data) VALUES (?, ?, 'users', ?::jsonb)", userId, kind, now.toString());
        jdbc.update("UPDATE users SET " + f.off() + " WHERE user_id = ?", userId);
        return new Result(1, 0);
    }

    private Result fieldOn(long userId, String kind) {
        FieldKind f = FIELDS.get(kind);
        JsonNode saved = archivedField(userId, kind);
        if (saved == null) return new Result(0, 0);
        if (kind.equals("nickname") && count("SELECT count(*) FROM users WHERE nickname = ? AND user_id <> ?",
                saved.path("nickname").asText(), userId) > 0) {
            return new Result(0, 1); // 그 사이 남이 가져갔다. 담아 둔 값은 남겨 둔다.
        }
        String set = String.join(", ", f.cols().stream().map(c -> c + " = r." + c).toList());
        jdbc.update("UPDATE users u SET " + set + " FROM jsonb_populate_record(NULL::users, ?::jsonb) r WHERE u.user_id = ?",
                saved.toString(), userId);
        jdbc.update("DELETE FROM test_archive WHERE user_id = ? AND kind = ?", userId, kind);
        return new Result(1, 0);
    }

    private void requireTest(long userId) {
        Boolean test = jdbc.query("SELECT is_test_account FROM users WHERE user_id = ?",
                rs -> rs.next() ? rs.getBoolean(1) : null, userId);
        if (test == null) throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        if (!test) throw new BusinessException(ErrorCode.NOT_TEST_ACCOUNT);
    }

    private JsonNode userRow(long userId) {
        return read(jdbc.queryForObject("SELECT to_jsonb(u)::text FROM users u WHERE user_id = ?", String.class, userId));
    }

    private JsonNode archivedField(long userId, String kind) {
        String s = jdbc.query("SELECT data::text FROM test_archive WHERE user_id = ? AND kind = ? ORDER BY id DESC LIMIT 1",
                rs -> rs.next() ? rs.getString(1) : null, userId, kind);
        return s == null ? null : read(s);
    }

    private ObjectNode pick(JsonNode row, List<String> cols) {
        ObjectNode o = om.createObjectNode();
        cols.forEach(c -> o.set(c, row.get(c)));
        return o;
    }

    private static String summary(JsonNode v, List<String> cols) {
        if (cols.size() > 1) { // 광고성 동의: 응답 시각이 없으면 미응답
            return v.path("ad_push_consent_at").isNull() || v.path("ad_push_consent_at").isMissingNode()
                    ? "미응답" : (v.path("ad_push_consent").asBoolean() ? "동의" : "거부");
        }
        JsonNode x = v.get(cols.getFirst());
        if (x == null || x.isNull()) return "없음";
        return x.isValueNode() ? x.asText() : "있음";
    }

    private JsonNode read(String s) {
        try { return om.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
