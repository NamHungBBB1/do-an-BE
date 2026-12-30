package com.doan.game.DTO.response;

import java.util.List;

/**
 * Lưu nháp xong. {@code revision}: gửi lại làm baseRevision ở lần lưu sau. {@code issues}: lỗi còn lại của cả bốn chương.
 * {@code warnings}: cảnh báo cá nhân hoá của game cũ, gỡ cùng phần cá nhân hoá.
 */
public record DraftSavedResponse(String code, int chapterNumber, String title, int revision,
                                 List<ContentIssue> issues, List<String> warnings) {
}
