package com.doan.game;

import com.doan.game.entity.Account;
import com.doan.game.entity.AccountRole;
import com.doan.game.entity.GameRelease;
import com.doan.game.enums.ChangeClass;
import com.doan.game.enums.Role;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.ChapterDraftRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Nội dung game 14 ngày qua HTTP thật (MockMvc + H2): lưu nháp kèm danh sách lỗi, chống lưu đè, chơi thử, phát hành đủ bốn chương,
 * bản đã phát hành đóng băng cùng luật chơi, đường công khai không lộ cảnh, lùi và thu hồi bản.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
        "app.assets.base-url=https://cdn.test.local/"})
@AutoConfigureMockMvc
class ContentFlowTest {

    @Autowired MockMvc mvc;
    @Autowired AccountRepository accountRepo;
    @Autowired AccountRoleRepository accountRoleRepo;
    @Autowired ReleaseChapterRepository releaseChapterRepo;
    @Autowired GameReleaseRepository releaseRepo;
    @Autowired ChapterDraftRepository draftRepo;
    @Autowired ChapterRepository chapterRepo;

    /**
     * Mọi class test dùng chung một H2 (jdbc:h2:mem:doan, DB_CLOSE_DELAY=-1) và surefire chạy class theo
     * thứ tự filesystem — Linux khác Windows. Trên CI (PR #26, 12/10) PlayFlowTest chạy trước và đã phát
     * hành 1.0.2, làm luồng này (mong "chưa phát hành" → 404, danh sách 2 bản) hỏng. Xoá sạch nội dung
     * trước khi chạy để luồng luôn bắt đầu từ trống, không phụ thuộc thứ tự. Thứ tự xoá theo khoá ngoại.
     */
    @BeforeEach
    void wipeContent() {
        releaseChapterRepo.deleteAll();
        releaseRepo.deleteAll();
        draftRepo.deleteAll();
        chapterRepo.deleteAll();
    }

    private static final List<String> CODES = List.of("CH01", "CH02", "CH03", "CH04");
    private static final String BG = "{{ASSET_BASE}}/a/bg1.webp";
    private final ObjectMapper json = new ObjectMapper();

    private static ObjectNode chapter(String code, String title) throws Exception {
        ObjectNode c = ContentTestSupport.seedChapter(code).put("title", title);
        c.withObject("/assets").put("BG_THU", BG);
        return c;
    }

    private ResultActions save(RequestPostProcessor who, String code, JsonNode content) throws Exception {
        return mvc.perform(put("/api/studio/chapters/" + code + "/draft").with(who).contentType(MediaType.APPLICATION_JSON)
                .content(content.toString()));
    }

    private ResultActions send(RequestPostProcessor who, String path, String body) throws Exception {
        return mvc.perform(post("/api/studio/" + path).with(who).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static ResultActions refused(ResultActions r, int status, int code) throws Exception {
        return r.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private JsonNode result(ResultActions r) throws Exception {
        return json.readTree(r.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).path("result");
    }

    /** Lưu + đánh dấu đã duyệt cả bốn chương, tên mỗi chương = title. */
    private void saveAndApproveAll(RequestPostProcessor who, String title) throws Exception {
        for (String code : CODES) {
            save(who, code, chapter(code, title)).andExpect(status().isOk());
            ContentTestSupport.approve(repos(), code, ChangeClass.PATCH, true);
        }
    }

    private void saveAndApprove(RequestPostProcessor who, String code, String title, ChangeClass cls) throws Exception {
        save(who, code, chapter(code, title)).andExpect(status().isOk());
        ContentTestSupport.approve(repos(), code, cls, true);
    }

    private void expectTitle(String path, String title) throws Exception {
        mvc.perform(get("/api/content/" + path)).andExpect(status().isOk()).andExpect(jsonPath("$.result.title").value(title));
    }

    private RequestPostProcessor admin() {
        Account a = new Account();
        a.setEmail("studio-" + System.nanoTime() + "@test.local");
        a.setDisplayName("Admin");
        a.setCreatedAt(Instant.now());
        a = accountRepo.save(a);
        AccountRole role = new AccountRole();  // PR B: service tra vai trong DB, không tin JWT
        role.setAccount(a);
        role.setRole(Role.ADMIN);
        role.setGrantedAt(Instant.now());
        accountRoleRepo.save(role);
        String id = a.getId().toString();
        return jwt().jwt(j -> j.subject(id)).authorities(new SimpleGrantedAuthority("SCOPE_ADMIN"));
    }

    @Test
    void draftPublishReadFreezeRollback() throws Exception {
        var admin = admin();
        refused(mvc.perform(put("/api/studio/chapters/CH01/draft").with(jwt().authorities(new SimpleGrantedAuthority("TYP_ACCOUNT")))
                .contentType(MediaType.APPLICATION_JSON).content(chapter("CH01", "x").toString())), 403, 3004);
        save(admin, "CH01", chapter("CH01", "Lần 1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.code").value("CH01"))
                .andExpect(jsonPath("$.result.chapterNumber").value(1))
                .andExpect(jsonPath("$.result.title").value("Lần 1"));

        // Chưa phát hành: FE hỏi bản hiện tại thì 404/1003, không phải lỗi máy chủ. Nháp chưa duyệt → 6005.
        refused(mvc.perform(get("/api/content/current")), 404, 1003);
        refused(send(admin, "releases", "{}"), 409, 6005);
        // Người phát hành chính là người sửa → 6007. Mới có một chương đã duyệt → 6016, nêu chương thiếu.
        ContentTestSupport.approve(repos(), "CH01", ChangeClass.PATCH, false);
        refused(send(admin, "releases", "{}"), 403, 6007);
        ContentTestSupport.approve(repos(), "CH01", ChangeClass.PATCH, true);
        refused(send(admin, "releases", "{}"), 409, 6016).andExpect(jsonPath("$.message").value(containsString("CH02, CH03, CH04")));
        refused(mvc.perform(get("/api/studio/releases/next").with(admin)), 409, 6016);

        saveAndApproveAll(admin, "Lần 1");
        refused(send(admin, "releases", "{\"version\":\"v1\"}"), 409, 6004);
        send(admin, "releases", "{\"version\":\"1.0.0\",\"note\":\"bản đầu\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value("1.0.0"))
                .andExpect(jsonPath("$.result.changeClass").value("MAJOR"))   // chương mới luôn là MAJOR
                .andExpect(jsonPath("$.result.current").value(true))
                .andExpect(jsonPath("$.result.chapters.length()").value(4));

        // Bản đóng băng: chương nào cũng kèm luật chơi, ảnh còn là placeholder.
        assertThat(releaseChapterRepo.findAll()).hasSize(4).allSatisfy(rc -> {
            JsonNode c = json.readTree(rc.getContent());
            assertThat(c.path("rules")).isEqualTo(json.readTree(getClass().getResourceAsStream("/game/rules.json")));
            assertThat(c.at("/assets/BG_THU").asText()).isEqualTo(BG);
        });

        // Công khai: chỉ tên chương và ngày, không cảnh, không luật, không mã đo.
        mvc.perform(get("/api/content/current")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andExpect(jsonPath("$.result.version").value("1.0.0"));
        String open = mvc.perform(get("/api/content/releases/1.0.0/chapters/ch02")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("immutable")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json.readTree(open).path("result")).isEqualTo(json.readTree(
                "{\"id\":\"CH02\",\"title\":\"Lần 1\",\"days\":[4,7],\"releaseVersion\":\"1.0.0\"}"));
        refused(mvc.perform(get("/api/content/releases/1.0.0/chapters/CH09")), 404, 1003);

        // Sửa một chương rồi phát hành: bản cũ nguyên, ba chương kia đi theo.
        save(admin, "CH01", chapter("CH01", "Lần 2")).andExpect(status().isOk());
        expectTitle("chapters/CH01", "Lần 1");   // nháp chưa phát hành
        // Nháp đã RELEASED không bị kéo về: sửa tiếp mở dòng nháp mới, revision nối tiếp.
        assertThat(draftRepo.findByChapter_IdOrderByUpdatedAtDesc(chapterRepo.findByCode("CH01").orElseThrow().getId()))
                .extracting(d -> d.getStatus() + "@" + d.getRevision()).containsExactlyInAnyOrder("RELEASED@2", "DRAFT@3");
        ContentTestSupport.approve(repos(), "CH01", ChangeClass.PATCH, true);
        send(admin, "releases", "{\"version\":\"1.0.1\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.changeClass").value("PATCH"))
                .andExpect(jsonPath("$.result.chapters.length()").value(4));
        expectTitle("releases/1.0.1/chapters/CH01", "Lần 2");
        expectTitle("releases/1.0.1/chapters/CH02", "Lần 1");
        expectTitle("releases/1.0.0/chapters/CH01", "Lần 1");

        // Không còn gì để phát hành: không nháp nào, luật trong code vẫn là luật của bản đang chạy.
        refused(send(admin, "releases", "{}"), 409, 6005);
        // Lùi bản: chỉ đổi con trỏ. Bản đang chạy không phải mới nhất thì không phát hành chồng lên.
        send(admin, "releases/1.0.0/current", "").andExpect(status().isOk()).andExpect(jsonPath("$.result.current").value(true));
        mvc.perform(get("/api/studio/releases").with(admin)).andExpect(jsonPath("$.result.length()").value(2))
                .andExpect(jsonPath("$.result[?(@.current == true)].version").value("1.0.0"));
        refused(send(admin, "releases", "{}"), 409, 6006);
    }

    /** Chỉ sửa luật trong code, không sửa cảnh nào: vẫn phát hành được, tính là đổi lớn. */
    @Test
    void changedRulesAloneCanBeReleased() throws Exception {
        var admin = admin();
        saveAndApproveAll(admin, "Bản 1");
        send(admin, "releases", "{}").andExpect(status().isOk());
        releaseChapterRepo.findAll().forEach(rc -> {   // như thể bản đang chạy được phát hành từ code có luật khác
            rc.setContent(rc.getContent().replace("\"fastMs\":1000", "\"fastMs\":900"));
            releaseChapterRepo.save(rc);
        });
        send(admin, "releases", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.result.version").value("2.0.0"));
        GameRelease now = releaseRepo.findByVersion("2.0.0").orElseThrow();
        assertThat(releaseChapterRepo.findByRelease_IdOrderByChapter_ChapterNumberAsc(now.getId())).hasSize(4)
                .allSatisfy(rc -> assertThat(rc.getContent()).contains("\"fastMs\":1000"));
    }

    /** Thu hồi bản lỗi: lùi về bản cũ hơn, bản bị thu hồi không dùng lại được; số hiệu sau đó vẫn đi lên. */
    @Test
    void recallRollsBackAndNumbersKeepGoingUp() throws Exception {
        var admin = admin();
        saveAndApproveAll(admin, "Bản 1");
        send(admin, "releases", "{}").andExpect(jsonPath("$.result.version").value("1.0.0"));
        saveAndApprove(admin, "CH01", "Bản lỗi", ChangeClass.MINOR);
        send(admin, "releases", "{}").andExpect(jsonPath("$.result.version").value("1.1.0"));

        refused(send(admin, "releases/1.1.0/recall", "{}"), 400, 1001);               // phải có lý do
        refused(send(admin, "releases/1.0.0/recall", "{\"reason\":\"x\"}"), 409, 6006);   // chỉ bản đang chạy
        send(admin, "releases/1.1.0/recall", "{\"reason\":\"sai số liệu cảnh 2\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value("1.0.0")).andExpect(jsonPath("$.result.current").value(true));
        assertThat(releaseRepo.findByVersion("1.1.0").orElseThrow().getRecallReason()).isEqualTo("sai số liệu cảnh 2");
        // Bản đã thu hồi không đặt lại được; không còn bản cũ hơn để lùi → từ chối, game không bao giờ mất bản hiện tại.
        refused(send(admin, "releases/1.1.0/current", ""), 409, 6006);
        refused(send(admin, "releases/1.0.0/recall", "{\"reason\":\"x\"}"), 409, 6006);

        // Đi lên từ số LỚN NHẤT kể cả bản đã thu hồi; CH01 giữ nội dung của bản đang chạy, không phải bản lỗi.
        saveAndApprove(admin, "CH02", "Chương 2 mới", ChangeClass.MINOR);
        send(admin, "releases", "{}").andExpect(jsonPath("$.result.version").value("1.2.0"));
        expectTitle("chapters/CH01", "Bản 1");
        expectTitle("chapters/CH02", "Chương 2 mới");
        mvc.perform(get("/api/studio/releases").with(admin)).andExpect(jsonPath("$.result[0].version").value("1.2.0"))
                .andExpect(jsonPath("$.result[1].recalledAt").isNotEmpty());
    }

    /** Đọc nháp kèm nội dung và xem trước bản sắp phát hành. */
    @Test
    void draftContentRoundTripAndReleasePreview() throws Exception {
        var admin = admin();
        refused(mvc.perform(get("/api/studio/chapters/CH01/draft").with(admin)), 404, 1003);
        ObjectNode sent = chapter("CH01", "Nháp");
        sent.put("ghiChuLa", "giữ").withObject("/scenes/0").putObject("truongLa").put("a", 1);
        save(admin, "CH01", sent).andExpect(status().isOk());

        // Tải về: URL thật; lưu lại nguyên vậy thì BE đổi về placeholder. Trường lạ không mất.
        JsonNode got = result(mvc.perform(get("/api/studio/chapters/ch01/draft").with(admin))
                .andExpect(jsonPath("$.result.draft.status").value("DRAFT")).andExpect(jsonPath("$.result.draft.revision").value(1)));
        assertThat(got.at("/content/assets/BG_THU").asText()).isEqualTo("https://cdn.test.local/a/bg1.webp");
        save(admin, "CH01", got.path("content")).andExpect(status().isOk());
        assertThat(draftRepo.findAll()).singleElement().satisfies(d -> {
            assertThat(json.readTree(d.getContent())).isEqualTo(sent);
            assertThat(d.getRevision()).isEqualTo(2);
        });

        // Xem trước: chạy đúng luật publish, không ghi gì.
        refused(mvc.perform(get("/api/studio/releases/next").with(admin)), 409, 6005);
        saveAndApproveAll(admin, "Đủ");
        mvc.perform(get("/api/studio/releases/next").with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value("1.0.0"))
                .andExpect(jsonPath("$.result.changeClass").value("MAJOR"))
                .andExpect(jsonPath("$.result.currentVersion").doesNotExist())
                .andExpect(jsonPath("$.result.drafts.length()").value(4));
        assertThat(releaseRepo.count()).isZero();
    }

    /** Hai người cùng mở một nháp: người lưu sau dựa trên bản cũ thì bị chặn, không đè mất chữ của người trước. */
    @Test
    void staleBaseRevisionIsRefused() throws Exception {
        var admin = admin();
        assertThat(result(saveOn(admin, 0, "A")).path("revision").asInt()).isEqualTo(1);
        assertThat(result(saveOn(admin, 1, "B")).path("revision").asInt()).isEqualTo(2);
        refused(saveOn(admin, 1, "C"), 409, 6015);
        assertThat(draftRepo.findAll()).singleElement().satisfies(d -> assertThat(d.getContent()).contains("\"title\":\"B\""));
        assertThat(result(save(admin, "CH01", chapter("CH01", "D"))).path("revision").asInt()).isEqualTo(3);   // không gửi thì không kiểm
    }

    private ResultActions saveOn(RequestPostProcessor who, int base, String title) throws Exception {
        return mvc.perform(put("/api/studio/chapters/CH01/draft").param("baseRevision", "" + base).with(who)
                .contentType(MediaType.APPLICATION_JSON).content(chapter("CH01", title).toString()));
    }

    /** Sai kiểu dữ liệu thì không lưu; lỗi nội dung thì vẫn lưu, trả trong issues, và chặn ở gửi duyệt / phát hành. */
    @Test
    void contentErrorsAreSavedButBlockSubmitAndRelease() throws Exception {
        var admin = admin();
        ObjectNode wrong = chapter("CH01", "x");
        wrong.withObject("/scenes/0/options/0").put("price", "bốn");
        refused(save(admin, "CH01", wrong), 400, 1001)
                .andExpect(jsonPath("$.message").value(containsString("scenes[0].options[0].price")));
        refused(save(admin, "CH05", chapter("CH01", "x")), 400, 1001);
        assertThat(draftRepo.count()).isZero();

        saveAndApproveAll(admin, "Tốt");
        mvc.perform(get("/api/studio/chapters/CH01/draft").with(admin))
                .andExpect(jsonPath("$.result.issues[?(@.level == 'ERROR')]").isEmpty())
                .andExpect(jsonPath("$.result.links.D01_TELL.dependsOn[0].id").value("D01_GIFT"))
                .andExpect(jsonPath("$.result.links.D01_TELL.affects[?(@.id == 'D14_SECRET')].chapter").value("CH04"));
        ObjectNode bad = chapter("CH01", "Hỏng");
        bad.withObject("/scenes/0/beats/0/cases/0").put("text", " ");
        String scene = bad.at("/scenes/0/id").asText();
        JsonNode issues = result(save(admin, "CH01", bad)).path("issues");
        assertThat(issues).anySatisfy(i -> assertThat(i).isEqualTo(json.readTree("{\"level\":\"ERROR\",\"chapter\":\"CH01\",\"sceneId\":\""
                + scene + "\",\"path\":\"beats[0].cases[0].text\",\"message\":\"Chưa có lời.\"}")));
        refused(send(admin, "chapters/CH01/submit", "{\"changeClass\":\"PATCH\"}"), 400, 1001)
                .andExpect(jsonPath("$.message").value(containsString("Chưa có lời")));
        // Chương khác vẫn gửi duyệt được. Phát hành thì kiểm cả game.
        send(admin, "chapters/CH02/submit", "{\"changeClass\":\"PATCH\"}").andExpect(status().isConflict());   // đã APPROVED
        save(admin, "CH02", chapter("CH02", "Sửa")).andExpect(status().isOk());
        send(admin, "chapters/CH02/submit", "{\"changeClass\":\"PATCH\"}").andExpect(status().isOk());
        ContentTestSupport.approve(repos(), "CH01", ChangeClass.PATCH, true);
        ContentTestSupport.approve(repos(), "CH02", ChangeClass.PATCH, true);
        refused(send(admin, "releases", "{}"), 400, 1001).andExpect(jsonPath("$.message").value(containsString("Chưa có lời")));
        assertThat(releaseRepo.count()).isZero();

        // Nháp khuôn game cũ: lưu được nhưng luôn là lỗi.
        assertThat(result(save(admin, "CH01", json.readTree("{\"id\":\"chapter-1\",\"scenes\":[]}"))).path("issues"))
                .anySatisfy(i -> assertThat(i.path("path").asText()).isEqualTo("format"));
    }

    @Test
    void sceneSchemaCarriesTheRules() throws Exception {
        JsonNode schema = result(mvc.perform(get("/api/studio/scene-schema").with(admin())));
        assertThat(schema.path("format").asText()).isEqualTo("days-1");
        assertThat(schema.at("/shapes/scene/period/values").size()).isEqualTo(5);
        assertThat(schema.at("/rules/measures").size()).isEqualTo(14);
    }

    /** Chơi thử nháp: cùng khối với bé chơi thật, bấm sai bị chặn, tự bấm tới cảnh cần xem, không ghi gì. */
    @Test
    void previewPlaysSavedDrafts() throws Exception {
        var admin = admin();
        refused(preview("{\"choices\":[]}", admin), 400, 1001);   // chưa có nháp nào
        for (String code : CODES) save(admin, code, chapter(code, "Nháp")).andExpect(status().isOk());

        JsonNode start = result(preview("{\"choices\":[]}", admin));
        assertThat(start.path("goalName").asText()).isEqualTo("Món em thích");
        assertThat(start.at("/question/sceneId").asText()).isEqualTo("D01_WORK");
        assertThat(start.has("reached") || start.has("choices")).isFalse();
        assertThat(start.at("/play/0/type").asText()).isEqualTo("COINS");
        JsonNode one = result(preview("{\"choices\":[{\"sceneId\":\"D01_WORK\",\"optionId\":\"MOM\"}]}", admin));
        assertThat(one.path("step").asInt()).isEqualTo(1);
        assertThat(one.path("coins").asInt()).isEqualTo(7);
        refused(preview("{\"choices\":[{\"sceneId\":\"D01_GIFT\",\"optionId\":\"TAKE\"}]}", admin), 409, 7005);
        refused(preview("{\"choices\":[{\"sceneId\":\"D01_WORK\",\"optionId\":\"X\"}]}", admin), 400, 7006);

        JsonNode far = result(preview("{\"choices\":[{\"sceneId\":\"D01_WORK\",\"optionId\":\"MOM\"}],\"autoTo\":\"D09_WORK\"}", admin));
        assertThat(far.path("reached").asBoolean()).isTrue();
        assertThat(far.path("day").asInt()).isEqualTo(9);
        assertThat(far.path("choices")).hasSize(far.path("step").asInt());
        // Gửi lại đúng các nút đó thì ra đúng chỗ đó.
        JsonNode again = result(preview("{\"choices\":" + far.path("choices") + "}", admin));
        assertThat(again.path("question")).isEqualTo(far.path("question"));
        assertThat(again.path("coins")).isEqualTo(far.path("coins"));
        // Không gặp thì đứng nguyên chỗ xuất phát.
        JsonNode never = result(preview("{\"choices\":[{\"sceneId\":\"D01_WORK\",\"optionId\":\"MOM\"}],\"autoTo\":\"KHONG_CO\"}", admin));
        assertThat(never.path("reached").asBoolean()).isFalse();
        assertThat(never.path("choices")).hasSize(1);
        assertThat(never.path("question")).isEqualTo(one.path("question"));

        // Nháp hỏng tới mức không chạy được → 1001 kèm lỗi, không phải lỗi máy chủ.
        ObjectNode bad = chapter("CH01", "Hỏng");
        bad.withObject("/scenes/0").putObject("when").put("var", "la").put("op", "==").put("value", 1);
        save(admin, "CH01", bad).andExpect(status().isOk());
        refused(preview("{\"choices\":[]}", admin), 400, 1001).andExpect(jsonPath("$.message").value(containsString("Điều kiện sai")));
        refused(mvc.perform(post("/api/studio/preview").with(jwt().authorities(new SimpleGrantedAuthority("TYP_ACCOUNT")))
                .contentType(MediaType.APPLICATION_JSON).content("{\"choices\":[]}")), 403, 3004);
        assertThat(releaseRepo.count()).isZero();
    }

    private ResultActions preview(String body, RequestPostProcessor who) throws Exception {
        return send(who, "preview", body);
    }

    /** Ba vai thật, duyệt qua API: Editor lưu + gửi, Reviewer duyệt, Manager phát hành rồi thu hồi. */
    @Test
    void editorReviewerManagerPublishThenRecall() throws Exception {
        var editor = withRole(Role.GAME_EDITOR);
        var reviewer = withRole(Role.GAME_REVIEWER);
        var manager = withRole(Role.GAME_MANAGER);
        for (String code : CODES) {   // lần lượt từng chương: lỗi "cả game còn thiếu" không chặn gửi duyệt
            save(editor, code, chapter(code, "Bản 1")).andExpect(status().isOk());
            send(editor, "chapters/" + code + "/submit", "{\"changeClass\":\"MINOR\",\"note\":\"chuong moi\"}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("SUBMITTED"));
        }
        refused(send(manager, "releases", "{}"), 409, 6005);   // chưa ai duyệt
        for (String code : CODES) {
            send(reviewer, "chapters/" + code + "/review", "{\"pass\":true}").andExpect(jsonPath("$.result.status").value("APPROVED"));
        }
        send(manager, "releases", "{\"note\":\"ban dau\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value("1.0.0"));
        assertThat(draftRepo.findAll()).extracting(d -> d.getStatus().name()).containsOnly("RELEASED");

        save(editor, "CH01", chapter("CH01", "Bản lỗi")).andExpect(status().isOk());
        send(editor, "chapters/CH01/submit", "{\"changeClass\":\"PATCH\"}").andExpect(status().isOk());
        send(reviewer, "chapters/CH01/review", "{\"pass\":true}").andExpect(status().isOk());
        send(manager, "releases", "{}").andExpect(jsonPath("$.result.version").value("1.0.1"));

        refused(send(editor, "releases/1.0.1/recall", "{\"reason\":\"x\"}"), 403, 3004);
        refused(send(reviewer, "releases/1.0.1/recall", "{\"reason\":\"x\"}"), 403, 3004);
        send(manager, "releases/1.0.1/recall", "{\"reason\":\"loi chu canh 1\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.version").value("1.0.0"));
        expectTitle("chapters/CH01", "Bản 1");
    }

    /** An account holding one Studio role, recorded in account_role (services read roles from the DB). */
    private RequestPostProcessor withRole(Role r) {
        Account a = new Account();
        a.setEmail(r.name().toLowerCase() + "-" + System.nanoTime() + "@test.local");
        a.setDisplayName(r.name());
        a.setCreatedAt(Instant.now());
        a = accountRepo.save(a);
        AccountRole role = new AccountRole();
        role.setAccount(a);
        role.setRole(r);
        role.setGrantedAt(Instant.now());
        accountRoleRepo.save(role);
        String id = a.getId().toString();
        return jwt().jwt(j -> j.subject(id)).authorities(new SimpleGrantedAuthority("SCOPE_" + r.name()));
    }

    private ContentTestSupport.Repos repos() {
        return new ContentTestSupport.Repos(releaseChapterRepo, releaseRepo, draftRepo, chapterRepo);
    }
}
