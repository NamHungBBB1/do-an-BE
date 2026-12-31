package com.doan.game.DTO.response;

import com.doan.game.DTO.response.GameRunResponse.PromiseView;
import java.util.List;

/** Ví xu của bé, chỉ đọc. {@code lines}: từng lần xu đổi, cũ trước; label null khi lần đổi đó không có tên. title: chuyện lúc đó, vì label có khi chỉ là chữ trên nút ("Mua"). */
public record GameWalletResponse(String goalName, int goalCoins, int day, boolean finished, int coins, int daysLeft,
                                 List<PromiseView> promises, List<Line> lines) {

    public record Line(int day, String title, int amount, int balanceAfter, String label) {
    }
}
