package com.doan.game.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.doan.game.DTO.response.ContentIssue;
import com.doan.game.exception.AppException;
import com.doan.game.service.impl.GamePlayer.Content;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/** Bộ kiểm Java phải ra đúng từng lỗi, đúng thứ tự như {@code check.js}; bộ ca sinh bằng scripts/game-check-cases.js. */
class ContentRulesGoldenTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ContentSchema SCHEMA = new ContentSchema(JSON);

    @Test
    void matchesReferenceChecker() throws IOException {
        JsonNode games = JSON.readTree(open("/game/games.json"));
        int cases = 0;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new GZIPInputStream(open("/game/check-cases.jsonl.gz")), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; cases++) {
                JsonNode want = JSON.readTree(line);
                JsonNode game = games.path(want.path("game").asText()).deepCopy();
                want.path("ops").forEach(op -> apply(game, op));
                JsonNode got = JSON.valueToTree(ContentRules.check(byCode(game), SCHEMA.rules()));
                assertThat(got).as("ca %d: %s %s", cases, want.path("name").asText(), want.path("ops")).isEqualTo(want.path("issues"));
            }
        }
        assertThat(cases).isGreaterThan(400);
    }

    @Test
    void seedGameIsCleanAndSurvivesTheMachine() throws IOException {
        Map<String, JsonNode> seed = seed();
        seed.values().forEach(SCHEMA::requireShape);
        assertThat(SCHEMA.check(seed)).noneMatch(ContentIssue::error);
        assertThat(GameTrial.machineProblem(new Content(seed.values(), SCHEMA.rules()))).isNull();
    }

    /** Bộ kiểm tĩnh không thấy được: khoản treo chỉ đóng ở một nhánh. Chơi máy phải thấy. */
    @Test
    void machineFindsAPromiseLeftOpenOnOneBranch() throws IOException {
        Map<String, JsonNode> seed = seed();
        ObjectNode last = (ObjectNode) seed.get("CH04").withArray("scenes").get(seed.get("CH04").path("scenes").size() - 1);
        last.withArray("onEnter").addObject().putObject("open").put("key", "minh-loan").put("amount", 2);
        assertThat(SCHEMA.check(seed)).noneMatch(ContentIssue::error);
        assertThat(GameTrial.machineProblem(new Content(seed.values(), SCHEMA.rules()))).contains("Minh trả tiền mượn");
    }

    @Test
    void shapeProblemsAreRefusedOrListed() throws IOException {
        refused(c -> c.put("days", 3), "days: phải là mảng");
        refused(c -> scene(c).put("day", "1"), "scenes[0].day");
        refused(c -> scene(c).putArray("when"), "scenes[0].when");
        refused(c -> scene(c).putArray("beats").add("lời"), "scenes[0].beats[0]");
        refused(c -> ((ObjectNode) c.at("/scenes/0/options/0")).putArray("effects").addObject().putObject("open").put("key", "a").put("amount", "HET"),
                "scenes[0].options[0].effects[0].open.amount");
        refused(c -> c.put("scenes", "x"), "scenes: phải là mảng");

        Map<String, JsonNode> seed = seed();
        scene((ObjectNode) seed.get("CH01")).put("period", "TRUA").remove("title");
        ((ObjectNode) seed.get("CH02")).put("id", "CH03");
        assertThat(SCHEMA.check(seed)).filteredOn(ContentIssue::error).containsExactlyInAnyOrder(
                new ContentIssue("ERROR", "CH01", "D01_WORK", "period", "Giá trị lạ: TRUA"),
                new ContentIssue("ERROR", "CH01", "D01_WORK", "title", "Còn thiếu."),
                new ContentIssue("ERROR", "CH02", null, "id", "Mã chương trong tệp phải là CH02."));
    }

    @Test
    void codeLongerThanTheColumnIsRefused() throws IOException {
        Map<String, JsonNode> seed = seed();
        ((ObjectNode) seed.get("CH01").at("/scenes/0/options/0")).put("id", "X".repeat(65));
        assertThat(SCHEMA.check(seed)).contains(
                new ContentIssue("ERROR", "CH01", "D01_WORK", "options[0].id", "Mã dài quá 64 ký tự."));
    }

    private static void refused(Consumer<ObjectNode> breakIt, String message) throws IOException {
        ObjectNode chapter = (ObjectNode) seed().get("CH01");
        breakIt.accept(chapter);
        assertThatThrownBy(() -> SCHEMA.requireShape(chapter)).isInstanceOf(AppException.class).hasMessageContaining(message);
    }

    private static ObjectNode scene(ObjectNode chapter) {
        return (ObjectNode) chapter.path("scenes").get(0);
    }

    private static Map<String, JsonNode> seed() throws IOException {
        return byCode(JSON.readTree(open("/game/games.json")).path("seed"));
    }

    private static Map<String, JsonNode> byCode(JsonNode game) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        game.forEach(c -> out.put(c.path("id").asText(), c));
        return out;
    }

    /** Thiếu {@code value} là xoá trường. */
    private static void apply(JsonNode game, JsonNode op) {
        List<JsonNode> path = new java.util.ArrayList<>();
        op.path("path").forEach(path::add);
        JsonNode at = game;
        for (JsonNode k : path.subList(0, path.size() - 1)) at = k.isInt() ? at.get(k.asInt()) : at.get(k.asText());
        JsonNode last = path.get(path.size() - 1);
        if (at instanceof com.fasterxml.jackson.databind.node.ArrayNode a) a.set(last.asInt(), op.get("value").deepCopy());
        else if (op.has("value")) ((ObjectNode) at).set(last.asText(), op.get("value").deepCopy());
        else ((ObjectNode) at).remove(last.asText());
    }

    private static InputStream open(String path) {
        return ContentRulesGoldenTest.class.getResourceAsStream(path);
    }
}
