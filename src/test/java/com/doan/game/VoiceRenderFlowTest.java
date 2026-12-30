package com.doan.game;

import com.doan.game.entity.Account;
import com.doan.game.entity.AccountRole;
import com.doan.game.entity.VoiceClip;
import com.doan.game.enums.Role;
import com.doan.game.enums.VoiceClipStatus;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.ChapterDraftRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.doan.game.repository.VoiceClipRepository;
import com.doan.game.service.impl.VoiceKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Giọng đọc 03/11 (spec kho ảnh + giọng mục 4.2–4.6): lưu nháp → câu chưa có tệp = MISSING → Editor bấm Sinh giọng → PENDING →
 * máy sinh (khoá header) lấy việc, nộp mp3 → tệp v/&lt;key&gt;.mp3, READY, nháp tự có voiceUrl. Sửa câu → gỡ giọng; sửa về câu cũ →
 * tự gắn lại giọng cũ, KHÔNG xếp sinh lại. Không gọi GitHub (test không có token).
 */
@SpringBootTest(properties = {"app.voice.worker-key=wk-test-123", "app.assets.dir=${java.io.tmpdir}/finteen-voice-test"})
@AutoConfigureMockMvc
class VoiceRenderFlowTest {

    private static final String WK = "X-Voice-Worker-Key";

    @Autowired MockMvc mvc;
    @Autowired com.doan.game.service.ContentService contentService;
    @Autowired AccountRepository accountRepo;
    @Autowired AccountRoleRepository accountRoleRepo;
    @Autowired VoiceClipRepository clipRepo;
    @Autowired ObjectMapper om;
    @Autowired VoiceKeys voiceKeys;
    @Autowired ReleaseChapterRepository releaseChapterRepo;
    @Autowired GameReleaseRepository releaseRepo;
    @Autowired ChapterDraftRepository draftRepo;
    @Autowired ChapterRepository chapterRepo;

    private static String chapter(String meLine) {
        return """
                {"id":"chapter-9","title":"Chuong giong","version":"1.0.0","initialStats":{"SAVING":50},
                 "scenes":[
                   {"id":"s1","type":"dialogue","speakerId":"ME","text":"%s","nextSceneId":"s2"},
                   {"id":"s2","type":"dialogue","speakerId":"AN","text":"Con sẽ để dành một nửa.","nextSceneId":"s3"},
                   {"id":"s3","type":"dialogue","speakerId":"AN","text":"Tắt giọng câu này.","voice":"off","nextSceneId":"s4"},
                   {"id":"s4","type":"dialogue","speakerId":"AN","text":"Con sẽ để dành một nửa.","nextSceneId":"end"},
                   {"id":"end","type":"ending"}
                 ],
                 "endingRules":{"priorityOrder":["x"],"endings":[]}}
                """.formatted(meLine);
    }

    @Test
    void renderOnlyNewLinesThenAttach() throws Exception {
        RequestPostProcessor editor = as(Role.GAME_EDITOR, "SCOPE_GAME_EDITOR");
        String v1 = chapter("Con được 500.000đ tiền mừng tuổi.");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk());

        // 3 câu đọc (s3 tắt), s2 và s4 trùng chữ + giọng → cùng khoá
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines").value(3))
                .andExpect(jsonPath("$.result.missing").value(3))
                .andExpect(jsonPath("$.result.items[0].readText").value("Con được 500.000 đồng tiền mừng tuổi."));

        // Reviewer không được bấm sinh
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(as(Role.GAME_REVIEWER, "SCOPE_GAME_REVIEWER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.queued").value(2))          // 2 khoá: s1, s2 (= s4)
                .andExpect(jsonPath("$.result.dispatched").value(false))
                .andExpect(jsonPath("$.result.dispatchNote").value("chưa cấu hình GITHUB_VOICE_TOKEN"));
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(editor))   // bấm lại: không xếp trùng
                .andExpect(jsonPath("$.result.queued").value(0))
                .andExpect(jsonPath("$.result.alreadyPending").value(2));

        // máy sinh: sai / thiếu khoá → 401
        mvc.perform(get("/api/voice-worker/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/voice-worker/jobs").header(WK, "sai")).andExpect(status().isUnauthorized());
        String body = mvc.perform(get("/api/voice-worker/jobs").header(WK, "wk-test-123"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode jobs = om.readTree(body).path("result");
        String meKey = null;
        String anKey = null;
        for (JsonNode j : jobs) {
            if (j.path("profile").asText().equals("nu-luu-loat")) {
                meKey = j.path("key").asText();
            } else if (j.path("readText").asText().equals("Con sẽ để dành một nửa.")) {
                anKey = j.path("key").asText();
            }
        }
        assertThat(meKey).isNotNull();
        assertThat(anKey).isNotNull();

        // nộp tệp không phải mp3 → 6008; nộp mp3 → DONE, tệp nằm ở kho
        mvc.perform(multipart("/api/voice-worker/clips/" + meKey).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg",
                        "<html>".getBytes())).header(WK, "wk-test-123"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(6008));
        byte[] mp3 = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};
        mvc.perform(multipart("/api/voice-worker/clips/" + meKey).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3))
                        .param("seconds", "3.4").header(WK, "wk-test-123"))
                .andExpect(status().isOk());
        Path saved = Path.of(System.getProperty("java.io.tmpdir"), "finteen-voice-test", "v", meKey + ".mp3");
        assertThat(Files.readAllBytes(saved)).isEqualTo(mp3);
        mvc.perform(post("/api/voice-worker/clips/" + anKey + "/failed").header(WK, "wk-test-123")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"error\":\"onnx hỏng\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.ready").value(1))
                .andExpect(jsonPath("$.result.failed").value(2))
                .andExpect(jsonPath("$.result.items[1].error").value("onnx hỏng"));
        // đọc nháp: câu vừa sinh có voiceUrl ngay, câu lỗi / tắt thì không
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl").value(org.hamcrest.Matchers.endsWith("/v/" + meKey + ".mp3")))
                .andExpect(jsonPath("$.result.content.scenes[1].voiceUrl").doesNotExist())
                .andExpect(jsonPath("$.result.content.scenes[2].voiceUrl").doesNotExist());

        // sửa câu của Mẹ → khoá mới → gỡ giọng; sửa về câu cũ → tự gắn lại giọng cũ, không xếp sinh lại
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON)
                .content(chapter("Con được 600.000đ tiền mừng tuổi."))).andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl").doesNotExist());
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[0].status").value("READY"));
        // editor tự ghi voiceUrl bậy → BE gỡ (chỉ BE ghi voiceUrl)
        String forged = v1.replace("\"Con sẽ để dành một nửa.\",\"nextSceneId\":\"s3\"",
                "\"Con sẽ để dành một nửa.\",\"voiceUrl\":\"https://x/v/bia.mp3\",\"nextSceneId\":\"s3\"");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(forged))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[1].voiceUrl").doesNotExist());

        // FAILED → bấm sinh lại thì xếp lại PENDING; máy sinh vừa hỏi việc (đang trực) → không gọi dựng máy, vẫn coi là đã giao
        mvc.perform(get("/api/voice-worker/jobs").header(WK, "wk-test-123")).andExpect(status().isOk());
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.queued").value(1))
                .andExpect(jsonPath("$.result.dispatched").value(true));
        assertThat(clipRepo.findByClipKey(anKey).orElseThrow().getStatus()).isEqualTo(VoiceClipStatus.PENDING);
        // máy sắp tắt: còn 1 việc → ở lại; BE quên dấu "đang trực" → lần bấm sau phải gọi dựng máy (test không có token)
        mvc.perform(post("/api/voice-worker/leaving").header(WK, "wk-test-123")).andExpect(jsonPath("$.result").value(1));
        mvc.perform(post("/api/voice-worker/leaving")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.alreadyPending").value(1))
                .andExpect(jsonPath("$.result.dispatched").value(false));
    }

    /** Bản thu tải lên theo cảnh (spec build/spec-tai-len-giong-theo-canh-2026-11-30.md mục 4, ca 1–4, 6). */
    @Test
    void uploadedRecordingPerScene() throws Exception {
        RequestPostProcessor editor = as(Role.GAME_EDITOR, "SCOPE_GAME_EDITOR");
        // Chữ riêng của test này: khoá giọng máy không trùng test khác (cùng một H2), không để lại việc PENDING.
        String base = """
                {"id":"chapter-9","title":"Ban thu","version":"1.0.0","initialStats":{"SAVING":50},
                 "scenes":[
                   {"id":"s1","type":"dialogue","speakerId":"ME","text":"Mẹ thu âm 500.000đ cho FinTeen.","nextSceneId":"s2"},
                   {"id":"s2","type":"dialogue","speakerId":"AN","text":"An dùng giọng máy cho FinTeen.","nextSceneId":"end"},
                   {"id":"end","type":"ending"}
                 ],
                 "endingRules":{"priorityOrder":["x"],"endings":[]}}
                """;
        VoiceKeys.Line machine = voiceKeys.lineOf(om.readTree(base).path("scenes").get(0));
        doneClip(machine);
        doneClip(voiceKeys.lineOf(om.readTree(base).path("scenes").get(1)));
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(base))
                .andExpect(status().isOk());
        byte[] mp3 = uniqueMp3();
        String h = sha20(mp3);
        String url = "/api/studio/chapters/CH04/voice/files";

        // 6: không phải mp3 / quá 5 MB → 6008; Reviewer → 403; cảnh không có ("khong-co") / không phải câu thoại ("end") → 400
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", "<html>".getBytes()))
                        .param("sceneId", "s1").with(editor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(6008));
        byte[] big = new byte[5 * 1024 * 1024 + 1];
        big[0] = 'I'; big[1] = 'D'; big[2] = '3';
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", big)).param("sceneId", "s1").with(editor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(6008));
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", "s1")
                        .with(as(Role.GAME_REVIEWER, "SCOPE_GAME_REVIEWER")))
                .andExpect(status().isForbidden());
        for (String bad : new String[]{"khong-co", "end"}) {
            mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", bad).with(editor))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1001));
        }
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).with(editor))
                .andExpect(status().isBadRequest());
        assertThat(clipRepo.findByClipKey(h)).isEmpty();
        Path stored = Path.of(System.getProperty("java.io.tmpdir"), "finteen-voice-test", "v", h + ".mp3");
        assertThat(stored).as("bị từ chối thì không ghi tệp").doesNotExist();

        // 1: tải hợp lệ → tệp + dòng DONE; tải lại đúng tệp → cùng h, không thêm dòng
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", "s1")
                        .param("seconds", "2.5").with(editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.voice").value("file:" + h))
                .andExpect(jsonPath("$.result.key").value(h))
                .andExpect(jsonPath("$.result.url").value("{{ASSET_BASE}}/v/" + h + ".mp3"));
        assertThat(Files.readAllBytes(stored)).isEqualTo(mp3);
        var clip = clipRepo.findByClipKey(h).orElseThrow();
        assertThat(clip.getStatus()).isEqualTo(VoiceClipStatus.DONE);
        assertThat(clip.getProfile()).isEqualTo("file");
        assertThat(clip.getReadText()).isEqualTo("Mẹ thu âm 500.000 đồng cho FinTeen.");
        long rows = clipRepo.count();
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", "s1").with(editor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.key").value(h));
        assertThat(clipRepo.count()).isEqualTo(rows);

        // 2: cảnh ghi file:h → voiceUrl trỏ bản thu, nguồn UPLOAD
        String withFile = base.replace("\"speakerId\":\"ME\",", "\"speakerId\":\"ME\",\"voice\":\"file:" + h + "\",");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(withFile))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl").value(org.hamcrest.Matchers.endsWith("/v/" + h + ".mp3")));
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[0].status").value("READY"))
                .andExpect(jsonPath("$.result.items[0].source").value("UPLOAD"))
                .andExpect(jsonPath("$.result.items[0].textChanged").value(false))
                .andExpect(jsonPath("$.result.items[1].source").value("GENERATED"));

        // 3: sửa chữ câu đang dùng bản thu → voiceUrl giữ nguyên, textChanged = true
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(withFile.replace("500.000đ", "600.000đ")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl").value(org.hamcrest.Matchers.endsWith("/v/" + h + ".mp3")));
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[0].textChanged").value(true));

        // Cùng tệp dùng cho cảnh khác (s2): chưa tải cho s2 → không báo lệch sai; tải cho s2 (lần sau thắng) rồi sửa chữ s2 → lệch;
        // tải lại đúng tệp cho s2 → hết lệch.
        String bothFile = withFile.replace("\"speakerId\":\"AN\",", "\"speakerId\":\"AN\",\"voice\":\"file:" + h + "\",");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(bothFile))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[1].sceneId").value("s2"))
                .andExpect(jsonPath("$.result.items[1].source").value("UPLOAD"))
                .andExpect(jsonPath("$.result.items[1].textChanged").value(false));
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", "s2").with(editor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.key").value(h));
        assertThat(clipRepo.count()).isEqualTo(rows);
        String bothEdited = bothFile.replace("An dùng giọng máy", "An đã sửa câu");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(bothEdited))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[0].textChanged").value(false))
                .andExpect(jsonPath("$.result.items[1].textChanged").value(true));
        mvc.perform(multipart(url).file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3)).param("sceneId", "s2").with(editor))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[1].textChanged").value(false));

        // 4: "Sinh giọng" không xếp câu file, kể cả khi tệp thiếu (file:<h lạ> → MISSING nhưng không vào hàng đợi)
        String missing = "abcdefabcdefabcdef01";
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(withFile.replace(h, missing)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(jsonPath("$.result.items[0].status").value("MISSING"))
                .andExpect(jsonPath("$.result.items[0].source").value("UPLOAD"));
        mvc.perform(post("/api/studio/chapters/CH04/voice").with(editor)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.queued").value(0))
                .andExpect(jsonPath("$.result.alreadyPending").value(0));
        assertThat(clipRepo.findByClipKey(missing)).isEmpty();

        // 2 (gỡ): xoá voice → voiceUrl về tệp giọng máy của câu
        assertThat(machine.profile()).isEqualTo("nu-luu-loat");
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON).content(base))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl")
                        .value(org.hamcrest.Matchers.endsWith("/v/" + machine.key() + ".mp3")));

        // 6: file: sai khuôn → câu không có giọng, không 500
        mvc.perform(put("/api/studio/chapters/CH04/draft").with(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(withFile.replace("file:" + h, "file:KHONG-HOP-LE")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/studio/chapters/CH04/draft").with(editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.content.scenes[0].voiceUrl").doesNotExist());
        mvc.perform(get("/api/studio/chapters/CH04/voice").with(editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.lines").value(1));   // chỉ còn s2 (= s4)
    }

    /** Ca 5: phát hành chương cá nhân hoá có câu file → voiceReady chứa h, bản công khai có voiceUrl tới bản thu. */
    @Test
    void personalizedReleaseFreezesUploadedRecording() throws Exception {
        RequestPostProcessor editor = as(Role.ADMIN, "SCOPE_ADMIN");
        String ch = """
                {"id":"chapter-1","title":"Ca nhan hoa","version":"2.0.0","initialStats":{"SAVING":50},
                 "personalization":{"tokens":{"item":{"default":"chiếc tai nghe","interest:SPORT":"đôi giày"}}},
                 "scenes":[
                   {"id":"s1","type":"dialogue","speakerId":"AN","text":"Mình muốn {{item}} quá!"%s,"nextSceneId":"end"},
                   {"id":"end","type":"ending"}
                 ],
                 "endingRules":{"priorityOrder":["x"],"endings":[]}}
                """;
        mvc.perform(put("/api/studio/chapters/CH01/draft").with(editor).contentType(MediaType.APPLICATION_JSON)
                .content(ch.formatted(""))).andExpect(status().isOk());
        byte[] mp3 = uniqueMp3();
        String h = sha20(mp3);
        mvc.perform(multipart("/api/studio/chapters/CH01/voice/files").file(new MockMultipartFile("file", "x.mp3", "audio/mpeg", mp3))
                .param("sceneId", "s1").with(editor)).andExpect(status().isOk());
        var repos = new ContentTestSupport.Repos(releaseChapterRepo, releaseRepo, draftRepo, chapterRepo);
        String v = ContentTestSupport.publishFresh(mvc, editor, repos,
                java.util.Map.of("CH01", ch.formatted(",\"voice\":\"file:" + h + "\"")), "ban thu");
        JsonNode frozen = om.readTree(releaseChapterRepo.findAll().get(0).getContent());
        assertThat(VoiceKeys.frozenReady(frozen)).as("personalization.voiceReady").contains(h);
        assertThat(contentService.releaseChapterFor(v, "CH01", java.util.Map.of()).path("scenes").get(0).path("voiceUrl").asText())
                .endsWith("/v/" + h + ".mp3");
    }

    /** Giọng máy đã có (chỉ dòng DB — readyKeys không đọc đĩa). */
    private void doneClip(VoiceKeys.Line l) {
        VoiceClip c = clipRepo.findByClipKey(l.key()).orElseGet(VoiceClip::new);
        c.setClipKey(l.key());
        c.setProfile(l.profile());
        c.setReadText(l.readText());
        c.setStatus(VoiceClipStatus.DONE);
        c.setPath("v/" + l.key() + ".mp3");
        c.setRequestedAt(Instant.now());
        c.setDoneAt(Instant.now());
        clipRepo.save(c);
    }

    private static byte[] uniqueMp3() {
        return ("ID3" + System.nanoTime()).getBytes(StandardCharsets.US_ASCII);
    }

    private static String sha20(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)).substring(0, 20);
    }

    @Test
    void renderedClipsSeededFromClipsJson() {
        // 52 giọng sinh tay trước đây (ops/voice/clips.json) có mặt DONE → câu giống hệt dùng lại, không sinh lại
        assertThat(clipRepo.findByClipKey("364b59d6f1d5c5faccc5").orElseThrow().getStatus()).isEqualTo(VoiceClipStatus.DONE);
        assertThat(clipRepo.count()).isGreaterThanOrEqualTo(52);
    }

    private RequestPostProcessor as(Role role, String scope) {
        Account a = new Account();
        a.setEmail("voice-render-" + role.name().toLowerCase() + "-" + System.nanoTime() + "@test.local");
        a.setDisplayName(role.name());
        a.setCreatedAt(Instant.now());
        a = accountRepo.save(a);
        AccountRole r = new AccountRole();
        r.setAccount(a);
        r.setRole(role);
        r.setGrantedAt(Instant.now());
        accountRoleRepo.save(r);
        String id = a.getId().toString();
        return jwt().jwt(j -> j.subject(id)).authorities(new SimpleGrantedAuthority(scope));
    }
}
