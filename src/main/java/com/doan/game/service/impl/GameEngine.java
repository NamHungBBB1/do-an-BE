package com.doan.game.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ tính của game 14 ngày (khuôn days-1): xu, khoản treo, bộ đếm, điều kiện. Hàm thuần, không đụng DB.
 * Dùng chung cho bé chơi thật, chơi thử ở Studio và khách dùng thử. Đổi luật ở đây là đổi xu của bé đang chơi:
 * {@code GamePlayerGoldenTest} chặn mọi thay đổi ngoài ý muốn.
 */
final class GameEngine {

    private GameEngine() {
    }

    /** Trạng thái lượt chơi, luôn tính lại từ các lựa chọn; không lưu xuống DB. */
    static final class State {
        int coins;
        final Map<String, String> choice = new HashMap<>();
        final Map<String, Integer> promise = new HashMap<>();
        final Map<String, Integer> tag = new HashMap<>();

        State(int coins) {
            this.coins = coins;
        }

        State copy() {
            State s = new State(coins);
            s.choice.putAll(choice);
            s.promise.putAll(promise);
            s.tag.putAll(tag);
            return s;
        }
    }

    /** Một lần xu đổi. */
    record Entry(int amount, int balanceAfter, String label) {
    }

    static JsonNode byKey(JsonNode list, String key) {
        for (JsonNode n : list) {
            if (key.equals(n.path("key").asText())) return n;
        }
        throw new IllegalArgumentException("rules thiếu " + key);
    }

    static int counter(JsonNode c, State run) {
        boolean count = "COUNT".equals(c.path("kind").asText());
        int total = 0;
        int on = 0;
        int a = 0;
        int b = 0;
        for (JsonNode id : c.path("scenes")) {
            String pick = run.choice.get(id.asText());
            if (pick == null) continue;
            if (count) {
                if (pick.equals(c.path("option").asText())) total++;
                continue;
            }
            // LATCH: đủ on.run lần liền thì bật, đủ off.run lần liền thì tắt
            a = pick.equals(c.path("on").path("option").asText()) ? a + 1 : 0;
            b = pick.equals(c.path("off").path("option").asText()) ? b + 1 : 0;
            if (a >= c.path("on").path("run").asInt()) on = 1;
            if (b >= c.path("off").path("run").asInt()) on = 0;
        }
        return count ? total : on;
    }

    /** Integer, String, hoặc null khi bé không gặp câu đó. */
    private static Object read(String name, State run, JsonNode rules, Integer paid) {
        int colon = name.indexOf(':');
        String kind = colon < 0 ? name : name.substring(0, colon);
        String key = colon < 0 ? "" : name.substring(colon + 1);
        return switch (kind) {
            case "coins" -> run.coins;
            case "paid" -> paid;
            case "choice" -> run.choice.get(key);
            case "count" -> counter(byKey(rules.path("counters"), key), run);
            case "promise" -> run.promise.getOrDefault(key, 0);
            case "tag" -> run.tag.getOrDefault(key, 0);
            default -> throw new IllegalArgumentException("biến lạ " + name);
        };
    }

    static boolean test(JsonNode cond, State run, JsonNode rules, Integer paid) {
        if (cond == null || cond.isMissingNode() || cond.isNull()) return true;
        if (cond.has("all")) {
            for (JsonNode c : cond.get("all")) if (!test(c, run, rules, paid)) return false;
            return true;
        }
        if (cond.has("any")) {
            for (JsonNode c : cond.get("any")) if (test(c, run, rules, paid)) return true;
            return false;
        }
        Object have = read(cond.path("var").asText(), run, rules, paid);
        String op = cond.path("op").asText();
        if ("MISSING".equals(op)) return have == null;
        if (have == null) return false; // bé không gặp câu đó: == và != đều sai
        JsonNode want = cond.path("value");
        boolean same = have instanceof Integer i ? want.isNumber() && want.asInt() == i : want.isTextual() && want.asText().equals(have);
        return switch (op) {
            case "==" -> same;
            case "!=" -> !same;
            case ">=" -> have instanceof Integer i && i >= want.asInt();
            case "<" -> have instanceof Integer i && i < want.asInt();
            default -> throw new IllegalArgumentException("phép so lạ " + op);
        };
    }

    /** Trả tiền. Thiếu xu: UP_TO trả hết số đang có, OWE ghi nợ cả khoản, còn lại không trừ. Trả về số thật sự trả. */
    private static int pay(State run, int amount, JsonNode fx, List<Entry> entries) {
        boolean enough = run.coins >= amount;
        String shortBy = fx.path("short").asText();
        int paid = enough ? amount : "UP_TO".equals(shortBy) ? run.coins : 0;
        if (!enough && "OWE".equals(shortBy)) run.promise.merge(fx.path("oweKey").asText(), amount, Integer::sum);
        move(run, -paid, fx, entries);
        return paid;
    }

    private static void move(State run, int amount, JsonNode fx, List<Entry> entries) {
        String label = fx.path("label").asText();
        move(run, amount, label.isEmpty() ? fx.path("text").asText() : label, fx.path("tag").asText(), entries);
    }

    private static void move(State run, int amount, String label, String tag, List<Entry> entries) {
        if (amount == 0) return;
        run.coins += amount;
        if (!tag.isEmpty()) run.tag.merge(tag, amount, Integer::sum);
        entries.add(new Entry(amount, run.coins, label));
    }

    /**
     * Mọi {@code if} trong một danh sách đọc cùng trạng thái {@code before}, không đọc trạng thái đang đổi dở.
     * {@code priced} là số xu vừa trả bằng {@code price} của nút, để {@code amount: "PAID"} đọc đúng.
     */
    private static void apply(JsonNode effects, State before, State run, JsonNode rules, List<Entry> entries, int priced) {
        for (JsonNode fx : effects) {
            if (!test(fx.get("if"), before, rules, null)) continue;
            int paid = priced;
            if (fx.path("gain").asInt() != 0) move(run, fx.get("gain").asInt(), fx, entries);
            if (fx.path("pay").asInt() != 0) paid = pay(run, fx.get("pay").asInt(), fx, entries);
            if (fx.hasNonNull("returnTag")) {
                String tag = fx.get("returnTag").asText();
                move(run, -Math.min(run.coins, Math.max(0, run.tag.getOrDefault(tag, 0))), fx, entries);
                run.tag.put(tag, 0);
            }
            if (fx.hasNonNull("open")) {
                JsonNode amount = fx.get("open").path("amount");
                int n = "PAID".equals(amount.asText()) ? paid : amount.asInt();
                if (n != 0) run.promise.merge(fx.get("open").path("key").asText(), n, Integer::sum);
            }
            for (JsonNode key : fx.path("settle")) {
                Integer n = run.promise.remove(key.asText());
                if (n == null) continue;
                JsonNode p = byKey(rules.path("promises"), key.asText());
                move(run, "TO_CHILD".equals(p.path("direction").asText()) ? n : -Math.min(n, run.coins), p.path("label").asText(), "", entries);
            }
        }
    }

    /** Vào cảnh: chạy {@code onEnter} ngay trên {@code run}. */
    static List<Entry> enter(JsonNode scene, State run, JsonNode rules) {
        List<Entry> entries = new ArrayList<>();
        apply(scene.path("onEnter"), run.copy(), run, rules, entries, 0);
        return entries;
    }

    /** Bấm một nút (đã kiểm {@link #canPick}): trả tiền, chạy hiệu ứng ngay trên {@code run}. Trả về số xu của nút. */
    static int choose(String sceneId, JsonNode option, State run, JsonNode rules, List<Entry> entries) {
        State before = run.copy();
        int paid = pay(run, option.path("price").asInt(), option, entries);
        apply(option.path("effects"), before, run, rules, entries, paid);
        run.choice.put(sceneId, option.path("id").asText());
        return paid;
    }

    static boolean canPick(JsonNode option, State run) {
        String shortBy = option.path("short").asText();
        return !shortBy.isEmpty() && !"HIDE".equals(shortBy) || run.coins >= option.path("price").asInt();
    }

    /** Thật sự sẽ trả bao nhiêu khi bấm nút này. */
    static int realPrice(JsonNode option, int coins) {
        int price = option.path("price").asInt();
        return price <= coins ? price : "UP_TO".equals(option.path("short").asText()) ? coins : 0;
    }
}
