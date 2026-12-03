package com.doan.game.DTO.response;

import com.doan.game.enums.ArchiveKind;

import java.time.Duration;

/** Bộ thời hạn lưu trữ đã ra giá trị (bảng hoặc mặc định). Hàm có tham số không thành trường JSON. */
public record ArchiveSettingValues(int imageDays, int audioDays, int releaseDays, int warnAssetDays, int warnReleaseDays,
                                   int keepReleases) {

    public int days(ArchiveKind kind) {
        return switch (kind) {
            case IMAGE -> imageDays;
            case AUDIO -> audioDays;
            case RELEASE -> releaseDays;
        };
    }

    public Duration countdown(ArchiveKind kind) {
        return Duration.ofDays(days(kind));
    }

    public int warnDays(ArchiveKind kind) {
        return kind == ArchiveKind.RELEASE ? warnReleaseDays : warnAssetDays;
    }

    /** Có ô nào thấp hơn mặc định (cảnh báo "quên trả thời hạn sau demo", luật 5). */
    public boolean below(ArchiveSettingValues d) {
        return imageDays < d.imageDays || audioDays < d.audioDays || releaseDays < d.releaseDays
                || warnAssetDays < d.warnAssetDays || warnReleaseDays < d.warnReleaseDays || keepReleases < d.keepReleases;
    }
}
