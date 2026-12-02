package com.rta.dignify.dto.pick;

import java.util.List;

/// 전체보기 한 페이지. `nextCursor`가 null이면 끝. 값은 그대로 다음 요청 `cursor`에 넣는다(안을 해석하지 말 것).
public record PickCardPage(List<PickCard> items, String nextCursor) {
}
