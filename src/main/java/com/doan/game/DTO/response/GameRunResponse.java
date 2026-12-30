package com.doan.game.DTO.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Chỗ bé đang đứng trong game 14 ngày: đoạn cần phát, rồi một câu hỏi. FE chỉ phát lại, không tính gì.
 * Không bao giờ có điều kiện, mã đo hay cảnh sắp tới. {@code question} null khi đã xong tối ngày 14.
 */
public record GameRunResponse(String goalName, int step, int day, String chapter, boolean finished, int coinsBefore, int coins,
                              int daysLeft, List<PromiseView> promises, List<PlayItem> play, Question question,
                              List<String> preload) {

    /** Khoản treo: TO_CHILD là người khác nợ bé, FROM_CHILD là bé nợ. */
    public record PromiseView(String label, String direction, int amount) {
    }

    /** {@code type} COINS dùng amount, balanceAfter, label; BEAT dùng các trường còn lại. Trường không dùng thì vắng mặt. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PlayItem(String type, String sceneId, Integer amount, Integer balanceAfter, String label,
                           Integer day, String period, String art, String speaker, String text, List<JsonNode> cast) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Picture(String art, List<JsonNode> cast) {
    }

    /** {@code price} là số xu thật sẽ trả; {@code goalDelayDays} là số ngày món mục tiêu bị lùi. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OptionView(String id, String text, String think, Picture picture, int price, int goalDelayDays) {
    }

    public record Question(String sceneId, String text, List<OptionView> options) {
    }
}
