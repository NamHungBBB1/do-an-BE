package com.doan.game.DTO.response;

import com.doan.game.DTO.response.GameRunResponse.Picture;
import com.doan.game.DTO.response.GameWalletResponse.Line;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Báo cáo của một bé, phụ huynh và giáo viên xem cùng một mẫu. {@code state}: NOT_STARTED, PLAYING, STOPPED (lớp đã đóng khi còn
 * dở) chỉ có {@code learner} và {@code day}; PREPARING và READY có đủ các mục. Mục nào trống thì không có trong {@code sections}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LearnerReportResponse(String state, Learner learner, Integer day, Instant finishedAt, Overall overall,
                                    List<Section> sections, List<Card> cards, Remembered remembered, Coins coins) {

    public record Learner(UUID slotId, String displayName) {
    }

    /** {@code cards} là {@code id} của các lần chọn làm chứng. */
    public record Overall(String text, List<Integer> cards) {
    }

    /** {@code type}: TRAITS, STRENGTHS, WATCH, DEPENDS, UNSURE. */
    public record Section(String type, List<Item> items) {
    }

    /** {@code reason} chỉ có ở UNSURE: NOT_MET, NOT_SCORED, FORCED, FAST. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Item(String measure, String label, String title, String text, String ask, String reason, List<Integer> cards) {
    }

    /** {@code skipped}: null, FORCED (thiếu xu) hoặc FAST (bấm quá nhanh); hai loại sau hiện ra nhưng không tính vào kết luận. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Card(int id, int day, String period, String line, String extent, String chosen, List<String> others,
                       List<String> notEnoughCoins, int coinsBefore, int coinsAfter, String skipped, Picture picture,
                       List<String> story, List<String> after) {
    }

    /** Chuyện bé chọn lại tối ngày 14. {@code again}: SAME hoặc DIFFERENT. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Remembered(int card, String again, String ask) {
    }

    /** Xu của bé qua các ngày, đủ mọi ngày kể cả ngày xu không đổi. {@code goal}: giá món mục tiêu. */
    public record Coins(int goal, List<CoinDay> days) {
    }

    /** {@code in}, {@code out} gồm cả xu cho mượn và được trả lại; {@code end} là số xu cuối ngày; {@code lines} là từng lần xu đổi. */
    public record CoinDay(int day, int in, int out, int end, List<Line> lines) {
    }
}
