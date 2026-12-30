package com.doan.game.DTO.request;

import jakarta.validation.constraints.NotNull;

/** Bé bấm một nút. {@code step} là số FE vừa nhận; {@code thinkMs} từ lúc câu hỏi hiện tới lúc bấm, trống hoặc âm là không đo được. */
public record GameChoiceRequest(@NotNull Integer step, @NotNull String sceneId, @NotNull String optionId, Integer thinkMs) {
}
