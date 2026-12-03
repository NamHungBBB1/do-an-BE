package com.doan.game.DTO.response;

/**
 * Xem trước tác động của thời hạn mới, không lưu gì. dueNow = số mục đang đếm sẽ đến lúc cất ngay; dueSoon = số mục sẽ nằm trong
 * "Sắp cất đi" (đã gồm dueNow, cùng cách đếm với GET /api/studio/archive/due-soon).
 */
public record ArchiveSettingsPreviewResponse(long dueNow, long dueSoon) {
}
