package com.doan.game.DTO.request;

/**
 * Thời hạn lưu trữ admin gửi lên (03/12, spec build/spec-don-tep-chinh-thoi-han-2026-12-03.md mục 2.4). Thiếu / null = dùng mặc
 * định của máy chủ. Dùng chung cho PUT và POST /preview.
 */
public record ArchiveSettingsRequest(Integer imageDays, Integer audioDays, Integer releaseDays, Integer warnAssetDays,
                                     Integer warnReleaseDays, Integer keepReleases) {
}
