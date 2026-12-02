package com.rta.dignify.dto.pick;

import java.util.List;

/// Picks 메인 한 응답. `latest`에서는 `match`에 나온 픽을 뺐다.
public record PickHome(List<PickCard> match, List<PickCard> latest) {
}
