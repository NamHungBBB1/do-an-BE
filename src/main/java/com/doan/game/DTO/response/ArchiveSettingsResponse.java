package com.doan.game.DTO.response;

import java.time.Instant;

/**
 * Màn quản trị thời hạn lưu trữ (03/12). mode = OFF | DRY_RUN | ON (chỉ đọc, đổi ở máy chủ). values = giá trị đang áp,
 * defaults = mặc định của máy chủ, belowDefault = có ô thấp hơn mặc định. updatedAt / updatedByName null khi chưa ai đổi.
 */
public record ArchiveSettingsResponse(String mode, ArchiveSettingValues values, ArchiveSettingValues defaults,
                                      boolean belowDefault, Instant updatedAt, String updatedByName) {
}
