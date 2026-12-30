package com.doan.game.DTO.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Chơi thử ở Studio: gửi lại mọi lựa chọn từ đầu. {@code autoTo}: máy bấm nút đầu tiên cho tới khi gặp cảnh này. */
public record GamePreviewRequest(@NotNull @Size(max = 300) List<@NotNull @Valid Pick> choices, String autoTo) {

    public record Pick(@NotNull String sceneId, @NotNull String optionId) {
    }
}
