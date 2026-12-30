package com.doan.game.service.impl;

import com.doan.game.DTO.response.ContentIssue;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Luật nội dung game 14 ngày, bản Java của {@code check.js} (hợp đồng Studio mục 5). Phải ra đúng từng lỗi, đúng thứ tự như bản
 * mẫu: {@code ContentRulesGoldenTest}. Đầu vào đã đúng kiểu dữ liệu ({@link ContentSchema#requireShape}).
 */
final class ContentRules {

    private static final Pattern VARS = Pattern.compile("coins|paid|(choice|promise|count|tag):.+");
    private static final Set<String> OPS = Set.of("==", "!=", ">=", "<", "MISSING");

    private record Scene(JsonNode json, String chapter, JsonNode chapterJson, String id) {
    }

    private final JsonNode rules;
    private final List<ContentIssue> out = new ArrayList<>();
    private final List<Scene> scenes = new ArrayList<>();
    private final Map<String, Integer> at = new HashMap<>();
    private final Map<String, JsonNode> promises = new LinkedHashMap<>();
    private final Set<String> opened = new LinkedHashSet<>();
    private final Set<String> closed = new HashSet<>();
    /** Cảnh đang kiểm. */
    private int index;
    private Scene scene;

    private ContentRules(Map<String, JsonNode> chapters, JsonNode rules) {
        this.rules = rules;
        chapters.forEach((code, c) -> c.path("scenes").forEach(s -> scenes.add(new Scene(s, code, c, s.path("id").asText()))));
        scenes.sort(Comparator.<Scene>comparingInt(s -> s.json.path("day").asInt()).thenComparingInt(s -> s.json.path("order").asInt()));
        for (int i = 0; i < scenes.size(); i++) at.put(scenes.get(i).id, i);
        rules.path("promises").forEach(p -> promises.put(p.path("key").asText(), p));
    }

    static List<ContentIssue> check(Map<String, JsonNode> chapters, JsonNode rules) {
        return new ContentRules(chapters, rules).run();
    }

    private List<ContentIssue> run() {
        Set<String> seen = new HashSet<>();
        Set<String> slots = new HashSet<>();
        Map<String, List<String>> measured = new HashMap<>();
        for (index = 0; index < scenes.size(); index++) {
            scene = scenes.get(index);
            JsonNode s = scene.json;
            JsonNode days = scene.chapterJson.path("days");
            int day = s.path("day").asInt();
            if (!seen.add(scene.id)) error("id", "Trùng mã cảnh.");
            if (day < days.path(0).asInt() || day > days.path(1).asInt()) error("day", "Ngày nằm ngoài chương.");
            if (!slots.add(day + "/" + s.path("order").asInt())) error("order", "Hai cảnh cùng thứ tự trong ngày.");
            condition(s.get("when"), "when", false);
            effects(s.path("onEnter"), "onEnter");
            beats(s.path("beats"), "beats", false);
            options(s);
            measure(s, measured);
        }
        wholeGame(measured);
        return out;
    }

    private void options(JsonNode s) {
        JsonNode options = s.path("options");
        boolean deep = s.hasNonNull("pick");
        boolean recall = "RECALL".equals(s.path("kind").asText());
        if (s.hasNonNull("recall")) {
            for (JsonNode o : options) {
                if (blank(s.get("recall").path("otherwise"), o.path("id").asText())) {
                    error("recall.otherwise", "Thiếu lời \"nếu chọn khác\" cho lựa chọn " + o.path("id").asText());
                }
            }
        }
        if (recall && scenes.stream().noneMatch(x -> x.json.hasNonNull("recall") && !x.json.path("options").isEmpty()
                && !x.json.hasNonNull("when") && !x.json.hasNonNull("pick"))) {
            error("kind", "Cần ít nhất một cảnh có hình mà bé nào cũng gặp.");
        }
        if (deep) {
            String trait = s.get("pick").path("trait").asText();
            if (!has(rules.path("measures"), m -> m.path("trait").asBoolean() && trait.equals(m.path("key").asText()))) {
                error("pick.trait", "Nét lạ: " + trait);
            }
            for (int n = 0; n < options.size(); n++) {
                if (blank(options.get(n), "reading")) {
                    error("options[" + n + "].reading", "Cảnh hỏi sâu: mỗi lựa chọn cần câu đọc cho báo cáo.");
                }
            }
            JsonNode m = s.path("measure");
            if (!trait.equals(m.path("key").asText()) || !"EXTRA".equals(m.path("occurrence").asText())
                    || has(options, o -> !filled(o, "signal"))) {
                error("measure", "Cảnh hỏi sâu phải khai measure EXTRA của đúng nét đó, và nút nào cũng có signal.");
            }
        } else if (has(options, o -> o.path("refutes").asBoolean())) {
            error("options", "`refutes` chỉ dùng ở cảnh hỏi sâu.");
        }
        if (options.isEmpty() && filled(s, "question") && !recall) error("options", "Có câu hỏi mà chưa có lựa chọn.");
        Set<String> ids = new HashSet<>();
        options.forEach(o -> ids.add(o.path("id").asText()));
        if (ids.size() < options.size()) error("options", "Trùng mã lựa chọn.");
        if (!options.isEmpty() && !has(options, o -> o.path("price").asDouble() == 0 || allowsShort(o))) {
            error("options", "Hết xu thì bé không bấm được nút nào.");
        }
        for (int n = 0; n < options.size(); n++) option(options.get(n), "options[" + n + "]");
    }

    private void option(JsonNode o, String p) {
        if (blank(o, "text")) error(p + ".text", "Chưa có chữ trên nút.");
        if (o.hasNonNull("price") && !(whole(o.get("price")) && o.get("price").asDouble() >= 0)) {
            error(p + ".price", "Giá phải là số nguyên từ 0.");
        }
        owes(o, p);
        if (has(o.path("effects"), f -> f.path("pay").asDouble() != 0)) {
            error(p + ".effects", "Tiền bé trả phải ghi ở `price`, để giá trên nút đúng với số bị trừ.");
        }
        if (allowsShort(o) && has(o.path("effects"), f -> whole(f.path("open").path("amount")))) {
            error(p + ".effects", "Nút cho phép thiếu xu thì khoản treo phải ghi `PAID`, không ghi số cố định.");
        }
        effects(o.path("effects"), p + ".effects");
        beats(o.path("result"), p + ".result", true);
    }

    private void measure(JsonNode s, Map<String, List<String>> measured) {
        if (!s.hasNonNull("measure")) return;
        JsonNode m = s.get("measure");
        JsonNode options = s.path("options");
        String key = m.path("key").asText();
        if (!has(rules.path("measures"), x -> key.equals(x.path("key").asText()))) error("measure.key", "Thước đo lạ.");
        condition(m.get("if"), "measure.if", false);
        Set<String> sides = new HashSet<>();
        options.forEach(o -> { if (filled(o, "signal")) sides.add(o.get("signal").asText()); });
        if (sides.size() < 2) error("measure", "Câu đo cần ít nhất một lựa chọn SHOWS và một NOT_SHOWS.");
        say(m.path("context"), "measure.context", false);
        for (int n = 0; n < options.size(); n++) {
            if (filled(options.get(n), "signal")) say(options.get(n).path("fact"), "options[" + n + "].fact", true);
        }
        if (!"EXTRA".equals(m.path("occurrence").asText())) {
            measured.computeIfAbsent(key, k -> new ArrayList<>()).add(m.path("occurrence").asText());
        }
    }

    private void wholeGame(Map<String, List<String>> measured) {
        // Báo cáo đếm số ván từ ván đầu.
        scenes.stream().collect(Collectors.groupingBy(x -> x.json.path("series").asText(""), LinkedHashMap::new, Collectors.toList()))
                .forEach((k, l) -> {
                    if (k.isEmpty()) return;
                    if (!l.get(0).json.hasNonNull("measure") || l.stream().skip(1).anyMatch(x -> x.json.hasNonNull("measure"))) {
                        out.add(new ContentIssue("ERROR", l.get(0).chapter, l.get(0).id, "series", "Chuỗi " + k + ": chỉ ván đầu có measure."));
                    }
                });
        scenes.stream().filter(x -> x.json.hasNonNull("pick"))
                .collect(Collectors.groupingBy(x -> x.json.get("pick").path("group").asText(), LinkedHashMap::new, Collectors.toList()))
                .forEach((g, l) -> {
                    if (!g.isEmpty() && l.stream().filter(x -> x.json.get("pick").path("fallback").asBoolean()).count() != 1) {
                        out.add(new ContentIssue("ERROR", null, null, "pick", "Nhóm " + g + ": cần đúng một cảnh dự phòng."));
                    }
                });
        for (JsonNode m : rules.path("measures")) {
            String times = measured.getOrDefault(m.path("key").asText(), List.of()).stream().sorted().collect(Collectors.joining(","));
            if (!times.equals("1,2")) {
                game(m.path("label").asText() + ": cần đúng lần 1 và lần 2, đang có [" + times + "].");
            }
        }
        for (String k : opened) {
            if (promises.containsKey(k) && !closed.contains(k)) {
                game("Khoản \"" + promises.get(k).path("label").asText() + "\" có lúc mở mà không cảnh nào đóng.");
            }
        }
    }

    // ------------------------------------------------------------------ từng phần của cảnh
    private void condition(JsonNode c, String path, boolean inResult) {
        if (c == null || c.isNull()) return;
        if (c.has("all") || c.has("any")) {
            (c.has("all") ? c.get("all") : c.get("any")).forEach(x -> condition(x, path, inResult));
            return;
        }
        String var = c.path("var").asText();
        String op = c.path("op").asText();
        if (!VARS.matcher(var).matches() || !OPS.contains(op)) {
            error(path, "Điều kiện sai: " + c);
            return;
        }
        String[] parts = var.split(":");
        String key = parts.length > 1 ? parts[1] : "";
        switch (parts[0]) {
            case "paid" -> {
                if (!inResult) error(path, "`paid` chỉ dùng trong kết quả của lựa chọn.");
            }
            case "promise" -> {
                if (!promises.containsKey(key)) error(path, "Khoản treo chưa khai báo: " + key);
            }
            case "count" -> {
                if (!has(rules.path("counters"), x -> key.equals(x.path("key").asText()))) error(path, "Bộ đếm chưa khai báo: " + key);
            }
            case "choice" -> remembers(key, op, c.path("value"), path, inResult);
            default -> { }
        }
    }

    private void remembers(String sceneId, String op, JsonNode value, String path, boolean inResult) {
        Integer j = at.get(sceneId);
        if (j == null) {
            error(path, "Nhớ lại cảnh không tồn tại: " + sceneId);
            return;
        }
        if (j > index || j == index && !inResult) error(path, "Nhớ lại cảnh xảy ra sau: " + sceneId);
        JsonNode target = scenes.get(j).json;
        if (!op.equals("MISSING") && !"RECALL".equals(target.path("kind").asText())
                && !has(target.path("options"), o -> Objects.equals(o.get("id"), value))) {
            error(path, "Lựa chọn " + value.asText() + " không có ở " + sceneId);
        }
    }

    private void beats(JsonNode list, String path, boolean inResult) {
        for (int n = 0; n < list.size(); n++) {
            String at = path + "[" + n + "]";
            JsonNode cases = list.get(n).path("cases");
            if (cases.isEmpty()) {
                error(at, "Nhịp trống.");
                continue;
            }
            if (cases.get(cases.size() - 1).hasNonNull("if")) {
                add("WARN", at, "Không có lời cho trường hợp còn lại: không nhánh nào khớp thì nhịp này bị bỏ qua.");
            }
            for (int m = 0; m < cases.size(); m++) {
                JsonNode x = cases.get(m);
                String p = at + ".cases[" + m + "]";
                condition(x.get("if"), p + ".if", inResult);
                if (!x.hasNonNull("if") && m < cases.size() - 1) error(p, "Trường hợp không điều kiện phải đứng cuối.");
                if (blank(x, "text")) error(p + ".text", "Chưa có lời.");
                picture(x, "art", p);
                x.path("cast").forEach(a -> picture(a, "asset", p));
                if (!filled(x, "art")) add("WARN", p + ".art", "Chưa có ảnh nền.");
                x.path("cast").forEach(a -> condition(a.get("if"), p + ".cast", inResult));
            }
        }
    }

    private void picture(JsonNode node, String field, String path) {
        if (filled(node, field) && !filled(scene.chapterJson.path("assets"), node.get(field).asText())) {
            error(path, "Ảnh chưa khai trong assets: " + node.get(field).asText());
        }
    }

    private void effects(JsonNode list, String path) {
        for (int n = 0; n < list.size(); n++) {
            JsonNode f = list.get(n);
            String p = path + "[" + n + "]";
            condition(f.get("if"), p + ".if", false);
            for (String v : List.of("gain", "pay")) {
                if (f.hasNonNull(v) && !(whole(f.get(v)) && f.get(v).asDouble() > 0)) error(p + "." + v, "Phải là số nguyên dương.");
            }
            if (f.path("pay").asDouble() != 0 && !Set.of("UP_TO", "OWE", "FREE").contains(f.path("short").asText())) {
                error(p + ".short", "Khoản tự trừ phải ghi rõ thiếu xu thì sao.");
            }
            owes(f, p);
            if (f.hasNonNull("open")) {
                String key = f.get("open").path("key").asText();
                opened.add(key);
                if (!promises.containsKey(key)) error(p + ".open", "Khoản treo chưa khai báo: " + key);
            }
            for (JsonNode key : f.path("settle")) {
                closed.add(key.asText());
                if (!promises.containsKey(key.asText())) error(p + ".settle", "Khoản treo chưa khai báo: " + key.asText());
            }
        }
    }

    private void owes(JsonNode x, String path) {
        if (!"OWE".equals(x.path("short").asText())) return;
        String key = x.path("oweKey").asText();
        opened.add(key);
        if (!promises.containsKey(key) || !"FROM_CHILD".equals(promises.get(key).path("direction").asText())) {
            error(path + ".oweKey", "Phải là khoản bé nợ đã khai báo.");
        }
    }

    /** Chữ cho báo cáo: một câu, hoặc danh sách trường hợp mà trường hợp cuối không có {@code if}. */
    private void say(JsonNode x, String path, boolean inResult) {
        if (x.isArray()) x.forEach(y -> condition(y.get("if"), path, inResult));
        boolean ok = x.isArray() ? !x.isEmpty() && !x.get(x.size() - 1).hasNonNull("if") && !has(x, y -> blank(y, "text"))
                : !x.asText("").isBlank();
        if (!ok) error(path, "Chưa đủ chữ cho báo cáo.");
    }

    // ------------------------------------------------------------------ hàm nhỏ
    private static boolean allowsShort(JsonNode option) {
        return filled(option, "short") && !"HIDE".equals(option.get("short").asText());
    }

    private static boolean whole(JsonNode n) {
        return n.isNumber() && n.canConvertToExactIntegral() && n.canConvertToInt();
    }

    private static boolean filled(JsonNode node, String field) {
        return !node.path(field).asText("").isEmpty();
    }

    private static boolean blank(JsonNode node, String field) {
        return !node.hasNonNull(field) || node.get(field).asText().isBlank();
    }

    private static boolean has(JsonNode list, java.util.function.Predicate<JsonNode> test) {
        for (JsonNode n : list) if (test.test(n)) return true;
        return false;
    }

    private void game(String message) {
        out.add(new ContentIssue("ERROR", null, null, "", message));
    }

    private void error(String path, String message) {
        add("ERROR", path, message);
    }

    private void add(String level, String path, String message) {
        out.add(new ContentIssue(level, scene.chapter, scene.id, path, message));
    }
}
