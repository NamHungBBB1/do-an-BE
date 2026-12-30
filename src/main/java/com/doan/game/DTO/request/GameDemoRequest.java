package com.doan.game.DTO.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Khách chơi thử ngày 1: gửi lại mọi lựa chọn từ đầu, máy chủ không lưu gì. */
public record GameDemoRequest(@NotNull @Size(max = 20) List<@NotNull @Valid Pick> choices) {

    public record Pick(@NotNull String sceneId, @NotNull String optionId) {
    }
}
