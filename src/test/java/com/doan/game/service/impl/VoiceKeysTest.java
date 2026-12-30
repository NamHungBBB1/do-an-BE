package com.doan.game.service.impl;

import com.doan.game.repository.VoiceClipRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Khoá giọng Java phải khớp TỪNG KÝ TỰ với Python (render_voice.py + voice/worker.py): key-vectors.json do
 * ops/voice/key_vectors.py sinh từ 52 câu đã có giọng + ca biên (emoji, gạch dài, "500.000đ", spokenText, tắt giọng, ghi đè).
 * Lệch một ký tự = BE coi câu cũ là câu mới → sinh lại / gỡ giọng đang đúng.
 */
class VoiceKeysTest {

    private final VoiceKeys keys = new VoiceKeys(Mockito.mock(VoiceClipRepository.class), new ObjectMapper(),
            Mockito.mock(com.doan.game.repository.ArchiveItemRepository.class));

    @Test
    void sameKeysAsPython() throws Exception {
        JsonNode vectors;
        try (InputStream in = new ClassPathResource("voice/key-vectors.json").getInputStream()) {
            vectors = new ObjectMapper().readTree(in);
        }
        assertThat(vectors.size()).isGreaterThanOrEqualTo(58);
        for (JsonNode v : vectors) {
            VoiceKeys.Line l = keys.lineOf(v.path("scene"));
            String id = v.path("scene").path("id").asText();
            if (v.path("profile").isNull()) {
                assertThat(l).as(id).isNull();
                continue;
            }
            assertThat(l).as(id).isNotNull();
            assertThat(l.profile()).as(id).isEqualTo(v.path("profile").asText());
            assertThat(l.readText()).as(id).isEqualTo(v.path("readText").asText());
            assertThat(l.key()).as(id).isEqualTo(v.path("key").asText());
        }
    }

    @Test
    void cleanMatchesRenderRules() {
        assertThat(VoiceKeys.clean("Con được 500.000đ — nhớ nhé… ✨  ok")).isEqualTo("Con được 500.000 đồng , nhớ nhé... ok");
        assertThat(VoiceRenderService.isMp3(new byte[]{'I', 'D', '3', 4})).isTrue();
        assertThat(VoiceRenderService.isMp3(new byte[]{(byte) 0xFF, (byte) 0xFB, 0, 0})).isTrue();
        assertThat(VoiceRenderService.isMp3("<html".getBytes())).isFalse();
    }

    /** Bản thu tải lên (30/11): "file:<20 hex>" → khoá = h, không băm chữ; sai khuôn → không có giọng, không ném lỗi. */
    @Test
    void uploadedFileVoiceUsesItsOwnKey() throws Exception {
        ObjectMapper om = new ObjectMapper();
        String scene = "{\"id\":\"S1\",\"speakerId\":\"AN\",\"text\":\"Con được 500.000đ\",\"voice\":\"%s\"}";
        VoiceKeys.Line l = keys.lineOf(om.readTree(scene.formatted("file:0123456789abcdef0123")));
        assertThat(l.profile()).isEqualTo("file");
        assertThat(l.key()).isEqualTo("0123456789abcdef0123");
        assertThat(l.readText()).isEqualTo("Con được 500.000 đồng");
        assertThat(l.url()).isEqualTo("{{ASSET_BASE}}/v/0123456789abcdef0123.mp3");
        for (String bad : new String[]{"file:", "file:0123456789ABCDEF0123", "file:0123", "file:0123456789abcdef01234",
                "file:../../etc/passwd0"}) {
            assertThat(keys.lineOf(om.readTree(scene.formatted(bad)))).as(bad).isNull();
        }
        // không có người nói → không đọc, kể cả có bản thu
        assertThat(keys.lineOf(om.readTree("{\"id\":\"S2\",\"text\":\"x\",\"voice\":\"file:0123456789abcdef0123\"}"))).isNull();
    }
}
