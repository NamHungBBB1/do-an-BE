package com.doan.game.DTO.response;

import com.doan.game.DTO.request.GamePreviewRequest;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;

/** Cùng dạng với lượt chơi thật để FE dùng chung màn chơi; {@code reached} và {@code choices} chỉ có khi gửi {@code autoTo}. */
public record GamePreviewResponse(@JsonUnwrapped GameRunResponse run,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reached,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<GamePreviewRequest.Pick> choices) {
}
