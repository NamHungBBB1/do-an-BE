package com.doan.game;

import com.doan.game.entity.Chapter;
import com.doan.game.entity.ChapterDraft;
import com.doan.game.entity.GameRelease;
import com.doan.game.entity.ReleaseChapter;
import com.doan.game.enums.ChangeClass;
import com.doan.game.enums.DraftStatus;
import com.doan.game.repository.ChapterDraftRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.doan.game.service.impl.ContentServiceImpl;
import com.doan.game.service.impl.VoiceKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Phát hành nội dung cho test KHÔNG thuộc Studio (play, quiz, report). Từ PR C (23/10) publish chỉ gom nháp đã duyệt
 * và BE tự tính số hiệu, nên các test này không còn tự đặt "1.0.2" / "1.0.3"… được nữa.
 *
 * Xoá sạch nội dung (như ContentFlowTest — mọi class dùng chung một H2, thứ tự class khác nhau giữa Linux và Windows),
 * lưu nháp qua API, đánh dấu APPROVED thẳng trong repo (bỏ khâu duyệt hai người — đã có test riêng ở
 * StudioDraftReviewFlowTest / ContentFlowTest), rồi phát hành bằng {@link #releaseLegacy}. Trả số hiệu (luôn 1.0.0).
 */
final class ContentTestSupport {

    private ContentTestSupport() {
    }

    record Repos(ReleaseChapterRepository releaseChapters, GameReleaseRepository releases,
                 ChapterDraftRepository drafts, ChapterRepository chapters) {

        void wipe() {
            releaseChapters.deleteAll();
            releases.deleteAll();
            drafts.deleteAll();
            chapters.deleteAll();
        }
    }

    /**
     * Đánh dấu nháp mới nhất của chương là APPROVED như Reviewer vừa duyệt. clearEditor: bỏ người sửa để người phát
     * hành không vướng luật "không tự phát hành nháp mình sửa" (6007).
     */
    static void approve(Repos repos, String code, ChangeClass cls, boolean clearEditor) {
        ChapterDraft d = repos.drafts().findTopByChapter_IdOrderByRevisionDesc(
                repos.chapters().findByCode(code).orElseThrow().getId()).orElseThrow();
        d.setStatus(DraftStatus.APPROVED);
        if (clearEditor) {
            d.setEditor(null);
        }
        d.setChangeClass(cls);
        d.setReviewedRevision(d.getRevision());
        repos.drafts().save(d);
    }

    static String publishFresh(MockMvc mvc, RequestPostProcessor admin, Repos repos, Map<String, String> chapters,
                               String note) throws Exception {
        repos.wipe();
        for (var e : chapters.entrySet()) {
            if (e.getKey().compareTo("CH04") > 0) {   // Studio chỉ nhận CH01–CH04; game cũ có 8 chương
                saveLegacyDraft(repos, e.getKey(), e.getValue());
                continue;
            }
            var res = mvc.perform(put("/api/studio/chapters/" + e.getKey() + "/draft").with(admin)
                    .contentType(MediaType.APPLICATION_JSON).content(e.getValue())).andReturn().getResponse();
            assertThat(res.getStatus()).as(res.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
            approve(repos, e.getKey(), ChangeClass.MAJOR, true);
        }
        return releaseLegacy(mvc, repos, note);
    }

    private static void saveLegacyDraft(Repos repos, String code, String json) throws IOException {
        Chapter c = new Chapter();
        c.setCode(code);
        c.setChapterNumber(Integer.parseInt(code.substring(2)));
        c.setTitle(new ObjectMapper().readTree(json).path("title").asText(code));
        c.setCreatedAt(Instant.now());
        ChapterDraft d = new ChapterDraft();
        d.setChapter(repos.chapters().save(c));
        d.setContent(json);
        d.setStatus(DraftStatus.APPROVED);
        d.setChangeClass(ChangeClass.MAJOR);
        d.setRevision(1);
        d.setReviewedRevision(1);
        d.setCreatedAt(Instant.now());
        d.setUpdatedAt(Instant.now());
        repos.drafts().save(d);
    }

    /**
     * Phát hành nội dung khuôn CŨ thẳng vào DB: API phát hành nay chỉ nhận khuôn days-1 đủ 4 chương, còn test của phần chơi cũ
     * vẫn cần bản cũ cho tới khi phần đó bị gỡ. Gom nháp APPROVED + chương còn lại của bản đang chạy, đóng băng giọng như thật.
     */
    static String releaseLegacy(MockMvc mvc, Repos repos, String note) {
        VoiceKeys voiceKeys = mvc.getDispatcherServlet().getWebApplicationContext().getBean(VoiceKeys.class);
        GameRelease current = repos.releases().findFirstByIsCurrentTrue().orElse(null);
        Map<Chapter, String> content = new LinkedHashMap<>();
        ChangeClass top = ChangeClass.PATCH;
        for (Chapter c : repos.chapters().findAllByOrderByChapterNumberAsc()) {
            ChapterDraft d = repos.drafts().findTopByChapter_IdOrderByRevisionDesc(c.getId()).orElse(null);
            String old = current == null ? null : repos.releaseChapters()
                    .findByRelease_IdAndChapter_Code(current.getId(), c.getCode()).map(ReleaseChapter::getContent).orElse(null);
            if (d != null && d.getStatus() == DraftStatus.APPROVED) {
                content.put(c, voiceKeys.freezeJson(d.getContent()));
                top = old == null || d.getChangeClass() == ChangeClass.MAJOR ? ChangeClass.MAJOR
                        : top == ChangeClass.PATCH ? d.getChangeClass() : top;
                d.setStatus(DraftStatus.RELEASED);
                repos.drafts().save(d);
            } else if (old != null) {
                content.put(c, old);
            }
        }
        GameRelease release = new GameRelease();
        release.setVersion(ReflectionTestUtils.invokeMethod(ContentServiceImpl.class, "nextVersion",
                repos.releases().findAll().stream().map(GameRelease::getVersion).toList(), top));
        release.setNote(note);
        release.setReleasedAt(Instant.now());
        release.setChangeClass(top);
        release.setCurrent(true);
        if (current != null) {
            current.setCurrent(false);
            repos.releases().save(current);
        }
        GameRelease saved = repos.releases().save(release);
        content.forEach((c, json) -> {
            ReleaseChapter rc = new ReleaseChapter();
            rc.setRelease(saved);
            rc.setChapter(c);
            rc.setContent(json);
            rc.setContentHash(ReflectionTestUtils.invokeMethod(ContentServiceImpl.class, "sha256", json));
            repos.releaseChapters().save(rc);
        });
        return saved.getVersion();
    }

    /** Một chương khuôn days-1 hợp lệ, lấy từ nội dung mẫu 14 ngày. */
    static ObjectNode seedChapter(String code) throws IOException {
        for (JsonNode c : new ObjectMapper().readTree(ContentTestSupport.class.getResourceAsStream("/game/games.json")).path("seed")) {
            if (code.equals(c.path("id").asText())) return (ObjectNode) c;
        }
        throw new IllegalArgumentException(code);
    }
}
