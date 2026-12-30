package com.doan.game.DTO.response;

import com.doan.game.DTO.response.GameRunResponse.Picture;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

/**
 * Báo cáo của lớp, chỉ cộng các em đã chơi xong. {@code state} WAITING (chưa đủ 5 em xong) chỉ có {@code progress} và
 * {@code learners}. Không gắn tên em vào thước đo nào.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClassReportResponse(String state, Progress progress, Overall overall, List<Shift> shifts, List<Measure> measures,
                                  List<Learner> learners) {

    public record Progress(int finished, int playing, int notStarted) {
    }

    /** {@code basedOn}: số em đã chơi xong lúc câu này được viết. */
    public record Overall(String text, int basedOn) {
    }

    /** Chỗ lớp chọn khác hẳn giữa hai hoàn cảnh; hai cảnh tính trên cùng {@code total} em. */
    public record Shift(String measure, String label, int total, String ask, Scene first, Scene second) {
    }

    public record Scene(int day, String question, Picture picture, List<Side> sides) {
    }

    /** {@code text} null khi không em nào chọn phía này. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Side(String text, int count) {
    }

    /** Số em: cả hai lần, tuỳ lúc, không lần nào, chưa đủ để biết. */
    public record Measure(String key, String label, boolean trait, boolean style, int both, int mixed, int neither, int unsure) {
    }

    /** {@code state} như báo cáo của một bé; {@code day} null khi chưa bắt đầu. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Learner(UUID slotId, String displayName, String state, Integer day) {
    }
}
