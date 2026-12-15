-- 테스트 계정에서 「끈」 데이터의 보관소(TestAccountService). 원래 행을 to_jsonb로 통째로 담고, 켤 때 같은 id로 되돌린다.
-- 앱이 읽는 쿼리는 안 건드린다 — 끈 행은 원래 테이블에 없으니 어디서도 안 보인다.
-- kind = 화면 항목(hype·pick…), item_id = 그 항목의 원래 행 id(픽이면 pick_id — 딸린 곡·🔥·신고도 같은 item_id로 묶인다),
-- tbl = 원래 테이블. users 칸(닉네임 등)은 item_id 없이 tbl='users'로 바꾸기 전 값만 담는다.
CREATE TABLE IF NOT EXISTS test_archive (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    kind VARCHAR(20) NOT NULL,
    item_id BIGINT,
    tbl VARCHAR(40) NOT NULL,
    data JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_test_archive_user ON test_archive (user_id, kind);
