package com.doan.game.DTO.response;

import com.doan.game.enums.ArchiveKind;

import java.time.Instant;
import java.util.Map;

/**
 * Con số cho huy hiệu "Sắp cất đi" (27/11). enabled = false khi chức năng tắt (mọi con số đếm ngày là 0). dueNowCount (03/12) =
 * số mục đang đếm đã đến lúc — hộp xác nhận "Dọn ngay". countdownDays = số ngày giữ hiện hành theo loại (chú thích nút Giữ lại).
 * lastSync = lần đồng bộ kho lưu trữ gần nhất, null khi chưa có / không đọc được.
 */
public record ArchiveSummaryResponse(boolean enabled, long dueSoonCount, long dueNowCount, long countingCount,
                                     long archivedCount, long restoringCount, long archivedBytes,
                                     Map<ArchiveKind, Integer> countdownDays, LastSync lastSync) {

    public record LastSync(Instant finishedAt, boolean ok) {
    }
}
