package com.doan.game.DTO.response;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Nháp mới nhất của một chương KÈM nội dung (23/10): Editor tải lại để sửa tiếp, Reviewer chơi thử trước khi duyệt.
 * content theo khuôn days-1, {{ASSET_BASE}} đã thay bằng tiền tố kho file (lưu lại nguyên vậy được —
 * BE tự đổi tiền tố về placeholder khi lưu).
 * issues: lỗi của cả bốn chương. warnings: cảnh báo cá nhân hoá của nháp (ràng buộc mềm, không chặn gửi duyệt — Hưng 17/11); rỗng = sạch.
 */
public record DraftContentResponse(DraftSummaryResponse draft, JsonNode content, List<ContentIssue> issues,
                                   List<String> warnings) {
}
