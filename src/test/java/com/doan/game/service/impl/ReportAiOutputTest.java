package com.doan.game.service.impl;

import com.doan.game.enums.AiProviderKind;
import com.doan.game.service.AiTextClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Đọc đầu ra AI + phân loại lỗi nhà cung cấp (13.4). Hàm thuần, không Spring. */
class ReportAiOutputTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String CLASS_PKG = "{\"kind\":\"CLASS_REPORT\",\"measures\":[{\"measure\":\"STATUS\"},{\"measure\":\"HONESTY\"}]}";

    /** Luật kiểm từng câu nằm ở {@link ReportRulesGoldenTest}; ở đây là đầu ra thô hỏng hình và phần được giữ lại. */
    @Test
    void rawOutputIsReadByPackageKind() throws Exception {
        JsonNode learner = JSON.readTree("{\"kind\":\"LEARNER_REPORT\",\"items\":[],\"cards\":[]}");
        JsonNode room = JSON.readTree(CLASS_PKG);
        for (String raw : new String[]{null, "", "không phải json", "[]", "{}"}) {
            assertThat(ReportAiOutput.check(learner, raw).words()).as(raw).isNull();
            assertThat(ReportAiOutput.check(learner, raw).errors()).as(raw).isNotEmpty();
            assertThat(ReportAiOutput.check(room, raw).words()).as(raw).isNull();
        }
        ReportAiOutput.Checked ok = ReportAiOutput.check(room,
                "{\"id\":\"1\",\"text\":\"Nhiều em giữ lời.\",\"measures\":[\"STATUS\",\"HONESTY\"]}");
        assertThat(ok.errors()).isEmpty();
        assertThat(ok.words().toString()).isEqualTo("{\"text\":\"Nhiều em giữ lời.\",\"measures\":[\"STATUS\",\"HONESTY\"]}");
    }

    @Test
    void batchSchemaAsksForTheIdOfEachPackage() throws Exception {
        for (String kind : new String[]{"LEARNER_REPORT", "CLASS_REPORT"}) {
            JsonNode one = ReportAiOutput.batchResponseSchema(JSON.createObjectNode().put("kind", kind)).path("properties")
                    .path("reports").path("items");
            assertThat(one.path("required").get(0).asText()).isEqualTo("id");
            assertThat(one.path("properties").has("id")).isTrue();
        }
    }

    @Test
    void classMilestones() {
        assertThat(ReportStore.thresholds(40)).containsExactly(java.util.Map.entry(14, 35), java.util.Map.entry(28, 70),
                java.util.Map.entry(40, 100));
        assertThat(ReportStore.reached(10, 4)).isEqualTo(-1);
        assertThat(ReportStore.reached(10, 5)).isEqualTo(35);
        assertThat(ReportStore.reached(10, 9)).isEqualTo(70);
        assertThat(ReportStore.reached(5, 5)).as("lớp nhỏ các mốc trùng nhau thì lấy mốc cao").isEqualTo(100);
        assertThat(ReportStore.reached(0, 0)).isEqualTo(-1);
    }

    private static AiTextClient.RawReply reply(int status, String body) {
        return new AiTextClient.RawReply(status, body, 5);
    }

    @Test
    void classifiesGeminiErrors() {
        String key = "AIzaSyTESTKEY1234567890";
        AiCallClassifier.Result minute = AiCallClassifier.classify(AiProviderKind.GEMINI, reply(429,
                "{\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"quota of project 123456789012\","
                        + "\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.QuotaFailure\",\"violations\":[{"
                        + "\"quotaMetric\":\"generativelanguage.googleapis.com/generate_content_free_tier_requests\","
                        + "\"quotaId\":\"GenerateRequestsPerMinutePerProjectPerModel-FreeTier\"}]},"
                        + "{\"@type\":\"type.googleapis.com/google.rpc.RetryInfo\",\"retryDelay\":\"36.5s\"}]}}"), key);
        assertThat(minute.outcome()).isEqualTo("QUOTA_MINUTE");
        assertThat(minute.retryDelaySeconds()).isEqualTo(37);
        assertThat(minute.message()).doesNotContain("123456789012").contains("######");
        assertThat(minute.quotaMetric()).contains("PerMinute");

        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(429, "{\"error\":{\"code\":429,\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.rpc.QuotaFailure\",\"violations\":[{\"quotaId\":"
                + "\"GenerateRequestsPerDayPerProjectPerModel-FreeTier\"}]}]}}"), key).outcome()).isEqualTo("QUOTA_DAY");
        AiCallClassifier.Result badKey = AiCallClassifier.classify(AiProviderKind.GEMINI, reply(400,
                "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"API key not valid: " + key + "\","
                        + "\"details\":[{\"@type\":\"type.googleapis.com/google.rpc.ErrorInfo\",\"reason\":"
                        + "\"API_KEY_INVALID\"}]}}"), key);
        assertThat(badKey.outcome()).isEqualTo("AUTH");
        assertThat(badKey.message()).doesNotContain(key);
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(400,
                "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"bad schema\"}}"), key).outcome())
                .isEqualTo("BAD_REQUEST");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(400,
                "{\"error\":{\"code\":400,\"status\":\"FAILED_PRECONDITION\",\"message\":\"location\"}}"), key).outcome())
                .isEqualTo("PRECONDITION");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(403, "{}"), key).outcome()).isEqualTo("AUTH");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(404, "{}"), key).outcome()).isEqualTo("NOT_FOUND");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(503, "oops"), key).outcome()).isEqualTo("SERVER");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(504, ""), key).outcome()).isEqualTo("TIMEOUT");
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(0, "HttpTimeoutException"), key).outcome())
                .isEqualTo("TIMEOUT");
        AiCallClassifier.Result safety = AiCallClassifier.classify(AiProviderKind.GEMINI, reply(200,
                "{\"candidates\":[{\"finishReason\":\"SAFETY\"}],\"usageMetadata\":{\"promptTokenCount\":10}}"), key);
        assertThat(safety.outcome()).isEqualTo("SAFETY");
        assertThat(safety.tokensIn()).isEqualTo(10);
        assertThat(AiCallClassifier.classify(AiProviderKind.GEMINI, reply(200,
                "{\"promptFeedback\":{\"blockReason\":\"OTHER\"}}"), key).outcome()).isEqualTo("SAFETY");
    }

    @Test
    void classifiesOpenRouter() {
        String key = "sk-or-v1-abcdef1234567890";
        assertThat(AiCallClassifier.classify(AiProviderKind.OPENROUTER, reply(402,
                "{\"error\":{\"code\":402,\"message\":\"Insufficient credits\"}}"), key).outcome()).isEqualTo("NO_CREDIT");
        assertThat(AiCallClassifier.classify(AiProviderKind.OPENROUTER, reply(502, "{}"), key).outcome())
                .isEqualTo("SERVER");
        assertThat(AiCallClassifier.classify(AiProviderKind.OPENROUTER, reply(200,
                "{\"error\":{\"code\":503,\"message\":\"upstream down\"}}"), key).outcome()).isEqualTo("SERVER");
        AiCallClassifier.Result ok = AiCallClassifier.classify(AiProviderKind.OPENROUTER, reply(200,
                "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}],"
                        + "\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}"), key);
        assertThat(ok.outcome()).isEqualTo("OK");
        assertThat(ok.text()).isEqualTo("{}");
        assertThat(ok.tokensOut()).isEqualTo(3);
        assertThat(AiCallClassifier.sanitize("key " + key + " and AIzaSyOTHERKEY0000000000", key))
                .isEqualTo("key *** and ***");
        // Khoá authorization của AI Studio (từ 28/05/2026) bắt đầu bằng "AQ."
        assertThat(AiCallClassifier.sanitize("bad AQ.Ab8RN6LtestOnlyNotARealKey_0000", null)).isEqualTo("bad ***");
    }
}
