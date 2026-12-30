package com.doan.game.service.impl;

import com.doan.game.DTO.response.ContentIssue;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Khuôn nội dung {@code days-1} (hợp đồng Studio 30/12): đúng kiểu dữ liệu mới lưu được ({@link #requireShape}), các lỗi còn lại
 * trả thành danh sách để người soạn sửa dần ({@link #check}). Khuôn nằm ở content/scene-schema.json, phát nguyên văn cho Studio.
 */
@Component
public class ContentSchema {

    private final JsonNode schema;
    private final JsonNode rules;

    public ContentSchema(ObjectMapper objectMapper) {
        rules = read(objectMapper, "game/rules.json");
        ObjectNode full = (ObjectNode) read(objectMapper, "content/scene-schema.json");
        full.set("rules", rules);
        schema = full;
    }

    private static JsonNode read(ObjectMapper mapper, String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return mapper.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("không đọc được " + path, e);
        }
    }

    /** Khuôn cảnh + {@code rules} cho Studio. */
    public JsonNode schema() {
        return schema;
    }

    /** Luật chơi của bản code này; lúc phát hành được chép vào từng chương. */
    public JsonNode rules() {
        return rules;
    }

    static boolean isDays(JsonNode chapter) {
        return GameRunService.FORMAT.equals(chapter.path("format").asText());
    }

    /** Nhóm quyết định của cảnh trong game CŨ. Chỉ còn PlayServiceImpl / PlayBatchV2 gọi; gỡ cùng hai lớp đó. */
    public static String choiceGroupOf(JsonNode scene) {
        String group = scene.path("choiceGroup").asText("");
        return group.isBlank() ? scene.path("id").asText() : group;
    }

    /** Sai kiểu dữ liệu → 400 / 1001 kèm đường dẫn. Trường lạ và khuôn khác days-1 không kiểm ở đây ({@link #check} báo lỗi). */
    public void requireShape(JsonNode chapter) {
        if (chapter == null || !chapter.isObject()) throw wrongType("content", "phải là JSON object của một chương");
        if (!chapter.path("scenes").isArray()) throw wrongType("scenes", "phải là mảng");
        if (isDays(chapter)) walk(chapter, "chapter", "", null);
    }

    /** Mọi lỗi của cả game. {@code chapters}: mã chương → nội dung đã qua {@link #requireShape}. */
    public List<ContentIssue> check(Map<String, JsonNode> chapters) {
        List<ContentIssue> shape = new ArrayList<>();
        Map<String, JsonNode> days = new java.util.LinkedHashMap<>();
        chapters.forEach((code, c) -> {
            if (!isDays(c)) {
                shape.add(new ContentIssue("ERROR", code, null, "format", "Chương không theo khuôn " + GameRunService.FORMAT + "."));
                return;
            }
            days.put(code, c);
            if (!code.equals(c.path("id").asText())) {
                shape.add(new ContentIssue("ERROR", code, null, "id", "Mã chương trong tệp phải là " + code + "."));
            }
            walk(c, "chapter", "", (path, message) -> shape.add(issueAt(code, c, path, message)));
        });
        List<ContentIssue> out = new ArrayList<>(ContentRules.check(days, rules));
        // Khuôn và luật cùng thấy một chỗ trống thì giữ câu của luật, rõ hơn.
        shape.removeIf(s -> out.stream().anyMatch(i -> s.path().equals(i.path())
                && java.util.Objects.equals(s.sceneId(), i.sceneId()) && java.util.Objects.equals(s.chapter(), i.chapter())));
        out.addAll(0, shape);
        return out;
    }

    /** Câu báo gộp: 5 lỗi đầu + còn bao nhiêu. */
    static String summary(List<ContentIssue> errors) {
        return String.join("; ", errors.stream().limit(5).map(i -> {
            String at = i.sceneId() != null ? i.sceneId() : i.chapter();
            return (at == null ? "" : at + " " + i.path() + ": ") + i.message();
        }).toList()) + (errors.size() > 5 ? "; … còn " + (errors.size() - 5) + " lỗi" : "");
    }

    /** {@code scenes[3].beats[0]} → cảnh thứ 4, đường dẫn tính từ trong cảnh. */
    private static ContentIssue issueAt(String code, JsonNode chapter, String path, String message) {
        if (!path.startsWith("scenes[")) return new ContentIssue("ERROR", code, null, path, message);
        int close = path.indexOf(']');
        String id = chapter.get("scenes").get(Integer.parseInt(path.substring(7, close))).path("id").asText(null);
        return new ContentIssue("ERROR", code, id, close + 2 > path.length() ? "" : path.substring(close + 2), message);
    }

    private interface Report {
        void add(String path, String message);
    }

    /** {@code report} null: ném khi sai kiểu. Khác null: chỉ báo trường thiếu và giá trị lạ (kiểu đã đúng từ lúc lưu). */
    private void walk(JsonNode node, String shape, String at, Report report) {
        if (!node.isObject()) throw wrongType(at, "phải là object");
        schema.path("shapes").path(shape).fields().forEachRemaining(f -> {
            JsonNode def = f.getValue();
            JsonNode value = node.path(f.getKey());
            String path = at.isEmpty() ? f.getKey() : at + "." + f.getKey();
            if (value.isMissingNode() || value.isNull()) {
                if (report != null && def.path("required").asBoolean()) report.add(path, "Còn thiếu.");
                return;
            }
            String type = def.path("type").asText();
            if (def.path("list").asBoolean()) {
                if (!value.isArray()) throw wrongType(path, "phải là mảng");
                for (int i = 0; i < value.size(); i++) one(value.get(i), type, def, path + "[" + i + "]", report);
            } else if (def.path("map").asBoolean()) {
                if (!value.isObject()) throw wrongType(path, "phải là object");
                value.fields().forEachRemaining(e -> one(e.getValue(), type, def, path + "." + e.getKey(), report));
            } else {
                one(value, type, def, path, report);
            }
        });
    }

    private void one(JsonNode v, String type, JsonNode def, String path, Report report) {
        switch (type) {
            case "string" -> require(v.isTextual(), path, "phải là chữ");
            case "number" -> require(v.isNumber(), path, "phải là số");
            case "integer" -> require(v.canConvertToExactIntegral() && v.canConvertToInt(), path, "phải là số nguyên");
            case "boolean" -> require(v.isBoolean(), path, "phải là true hoặc false");
            case "amount" -> require(v.canConvertToExactIntegral() && v.canConvertToInt() || "PAID".equals(v.textValue()), path,
                    "phải là số nguyên hoặc PAID");
            case "any" -> require(v.isValueNode(), path, "phải là một giá trị");
            case "condition" -> condition(v, path);
            case "say" -> {
                require(v.isTextual() || v.isArray(), path, "phải là một câu hoặc danh sách { if, text }");
                for (int i = 0; i < v.size(); i++) walk(v.get(i), "sentence", path + "[" + i + "]", report);
            }
            default -> walk(v, type, path, report);
        }
        if (report != null && def.has("values")) {
            for (JsonNode allowed : def.get("values")) if (allowed.equals(v)) return;
            report.add(path, "Giá trị lạ: " + v.asText());
        }
    }

    private static void condition(JsonNode c, String path) {
        require(c.isObject(), path, "phải là object điều kiện");
        for (String group : List.of("all", "any")) {
            if (!c.has(group)) continue;
            require(c.get(group).isArray(), path + "." + group, "phải là mảng");
            for (int i = 0; i < c.get(group).size(); i++) condition(c.get(group).get(i), path + "." + group + "[" + i + "]");
        }
        require(c.path("var").isMissingNode() || c.get("var") instanceof TextNode, path + ".var", "phải là chữ");
        require(c.path("value").isMissingNode() || c.get("value").isValueNode(), path + ".value", "phải là một giá trị");
    }

    private static void require(boolean ok, String path, String message) {
        if (!ok) throw wrongType(path, message);
    }

    private static AppException wrongType(String path, String message) {
        return new AppException(ErrorCode.VALIDATION_FAILED, path + ": " + message);
    }
}
