package com.doan.game.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.doan.game.service.impl.GamePlayer.Evidence;
import com.doan.game.service.impl.ReportRules.ClassFacts;
import com.doan.game.service.impl.ReportRules.Facts;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Luật báo cáo và bộ kiểm lời bên Java phải ra đúng như bộ mẫu {@code report.js}. Chỉ sinh lại {@code reports.jsonl.gz} (bằng
 * {@code lam-mau-bao-cao-java.js}) khi cố ý đổi luật.
 */
class ReportRulesGoldenTest {

    private static final ObjectMapper JSON = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private static JsonNode rules;
    private static List<JsonNode> cases;

    @BeforeAll
    static void load() throws IOException {
        rules = JSON.readTree(ReportRulesGoldenTest.class.getResourceAsStream("/game/rules.json"));
        cases = lines("/game/reports.jsonl.gz");
    }

    @Test
    void sectionsAndRuleWordingMatchTheReference() throws IOException {
        List<JsonNode> played = lines("/game/runs.jsonl.gz");
        int n = 0;
        for (JsonNode c : of("PLAYED", "KID")) {
            Facts f = facts(c.has("run") ? played.get(c.path("run").asInt()).path("evidence") : c.path("evidence"));
            String at = "ca " + n++;
            ObjectNode got = JSON.valueToTree(f);
            got.path("cards").forEach(x -> ((ObjectNode) x).retain("step", "extent", "skipped"));
            if (got.path("remembered").isObject()) ((ObjectNode) got.path("remembered")).remove("ask");
            assertThat(got).as(at).isEqualTo(c.path("report"));
            assertThat(JSON.<JsonNode>valueToTree(ReportRules.ruleOverall(f, "con"))).as(at).isEqualTo(c.path("con"));
            assertThat(JSON.<JsonNode>valueToTree(ReportRules.ruleOverall(f, "em"))).as(at).isEqualTo(c.path("em"));
            assertThat(ReportRules.worthWriting(f)).as(at).isEqualTo(c.path("worth").asBoolean());
            Facts back = JSON.readValue(JSON.writeValueAsString(f), Facts.class);
            assertThat(back).as(at + ": lưu rồi đọc lại").isEqualTo(f);
        }
        assertThat(n).isEqualTo(400);
    }

    @Test
    void writtenWordsAreAcceptedAndRefusedLikeTheReference() {
        int n = 0;
        int ok = 0;
        for (JsonNode c : of("KID")) {
            JsonNode pkg = ReportAiOutput.learnerPackage(facts(c.path("evidence")), "con");
            for (JsonNode w : c.path("words")) {
                ReportAiOutput.Checked got = ReportAiOutput.checkWords(pkg, w.path("words"));
                String at = "bài " + n++ + ": " + w.path("words");
                assertThat(got.errors().stream().map(ReportRulesGoldenTest::kind).toList()).as(at)
                        .isEqualTo(Stream.of(JSON.convertValue(w.path("errors"), String[].class)).map(ReportRulesGoldenTest::kind).toList());
                assertThat(got.words() == null).as(at).isEqualTo(w.path("overall").isNull());
                if (got.words() == null) continue;
                ok++;
                assertThat(got.words().path("overall")).as(at).isEqualTo(w.path("overall"));
                assertThat(got.words().path("items").findValuesAsText("measure")).as(at).isEqualTo(w.path("items").findValuesAsText("measure"));
            }
        }
        assertThat(n).isEqualTo(1440);
        assertThat(ok).isGreaterThan(200);
    }

    @Test
    void classNumbersAndWordsMatchTheReference() {
        List<Facts> kids = of("KID").stream().map(c -> facts(c.path("evidence"))).toList();
        int shifts = 0;
        for (JsonNode c : of("CLASS")) {
            int from = c.path("from").asInt();
            ClassFacts got = ReportRules.buildClass(kids.subList(from, from + c.path("size").asInt()), rules);
            assertThat(JSON.<JsonNode>valueToTree(got.measures())).isEqualTo(c.path("measures"));
            ArrayNode places = JSON.valueToTree(got.shifts());
            places.forEach(s -> Stream.of("first", "second").forEach(k -> ((ObjectNode) s.path(k)).remove("picture")));
            assertThat(places).isEqualTo(c.path("shifts"));
            shifts += places.size();
            if (!c.path("ready").asBoolean()) {
                assertThat(got.measures()).isEmpty();
                continue;
            }
            assertThat(ReportRules.ruleClassOverall(got)).isEqualTo(c.path("overall").asText());
            JsonNode pkg = ReportAiOutput.classPackage(got);
            for (JsonNode w : c.path("words")) {
                assertThat(kind(ReportAiOutput.checkClassWords(pkg, w.path("words")))).as(w.toString())
                        .isEqualTo(kind(w.path("error").isNull() ? null : w.path("error").asText()));
            }
        }
        assertThat(shifts).isGreaterThan(20);
    }

    /** Gói gửi đi không mang gì ngoài các mục đủ dữ liệu. */
    @Test
    void packageLeavesOutUnsureMeasuresAndSkippedPicks() {
        for (JsonNode c : of("KID")) {
            Facts f = facts(c.path("evidence"));
            JsonNode pkg = ReportAiOutput.learnerPackage(f, "em");
            List<Integer> out = f.cards().stream().filter(x -> x.skipped() != null || x.measure() == null).map(ReportRules.Card::step).toList();
            pkg.path("cards").forEach(x -> assertThat(out).doesNotContain(x.path("id").asInt()));
            f.items().stream().filter(i -> "UNSURE".equals(i.section()))
                    .forEach(i -> assertThat(pkg.path("items").findValuesAsText("measure")).doesNotContain(i.measure()));
            assertThat(pkg.toString()).doesNotContain("thinkMs", "https://");
        }
    }

    private static List<JsonNode> of(String... types) {
        return cases.stream().filter(c -> List.of(types).contains(c.path("type").asText())).toList();
    }

    private static Facts facts(JsonNode evidence) {
        return ReportRules.build(JSON.convertValue(evidence, new TypeReference<List<Evidence>>() { }), rules, scene -> "hỏi lại " + scene);
    }

    /** "STATUS: BANNED: kém" → "BANNED"; từ nào bắt được trước thì hai bên có thể khác nhau. */
    private static String kind(String error) {
        if (error == null) return null;
        String[] parts = error.split(": ");
        String first = parts[0];
        boolean code = List.of("SHAPE", "TOO_LONG", "RAW_CODE", "BANNED", "NUMBER", "MEASURES").contains(first);
        return code ? first : ("overall".equals(first) ? "overall " : "") + parts[1];
    }

    private static List<JsonNode> lines(String path) throws IOException {
        List<JsonNode> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(ReportRulesGoldenTest.class.getResourceAsStream(path)), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) out.add(JSON.readTree(line));
        }
        return out;
    }
}
