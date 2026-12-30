package com.doan.game.DTO.response;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Nháp mới nhất của một chương KÈM nội dung (23/10): Editor tải lại để sửa tiếp, Reviewer chơi thử trước khi duyệt.
 * content theo khuôn days-1, {{ASSET_BASE}} đã thay bằng tiền tố kho file (lưu lại nguyên vậy được —
 * BE tự đổi tiền tố về placeholder khi lưu).
 * issues: lỗi của cả bốn chương. published: nội dung chương ở bản đang chạy để so thay đổi, null khi chưa phát hành lần nào.
 * links: theo mã cảnh của chương này, cảnh nào dính tới cảnh nào.
 */
public record DraftContentResponse(DraftSummaryResponse draft, JsonNode content, JsonNode published, List<ContentIssue> issues,
                                   Map<String, SceneLinksResponse> links) {
}
