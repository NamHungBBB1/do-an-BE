package com.doan.game.DTO.response;

/**
 * Một chỗ sai trong nội dung game. ERROR chặn gửi duyệt và phát hành, WARN chỉ nhắc. {@code chapter} và {@code sceneId} null là
 * lỗi của cả game; {@code path} là đường dẫn trong cảnh, ví dụ {@code beats[0].cases[1].text}.
 */
public record ContentIssue(String level, String chapter, String sceneId, String path, String message) {

    public boolean error() {
        return "ERROR".equals(level);
    }
}
