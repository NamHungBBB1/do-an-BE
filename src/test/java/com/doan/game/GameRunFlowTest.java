package com.doan.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.doan.game.entity.Account;
import com.doan.game.entity.Chapter;
import com.doan.game.entity.GameRelease;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.ReleaseChapter;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.SlotStatus;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.ArchiveItemRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameChoiceRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Game 14 ngày qua HTTP: bắt đầu, bấm, gửi lại, hai lần bấm cùng lúc, đổi bản giữa chừng, món mục tiêu, khách chơi thử. */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true")
@AutoConfigureMockMvc
class GameRunFlowTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired LearnerGroupRepository groups;
    @Autowired LearnerSlotRepository slots;
    @Autowired ChapterRepository chapters;
    @Autowired GameReleaseRepository releases;
    @Autowired ReleaseChapterRepository releaseChapters;
    @Autowired GameRunRepository runs;
    @Autowired GameChoiceRepository choices;
    @Autowired ArchiveItemRepository archive;

    private final List<ReleaseChapter> myReleaseChapters = new ArrayList<>();
    private final List<GameRelease> myReleases = new ArrayList<>();
    private final List<Chapter> myChapters = new ArrayList<>();
    private List<GameRelease> wasCurrent;
    private Account owner;
    private LearnerSlot slot;

    record Reply(int status, int code, JsonNode result) {
    }

    @BeforeEach
    void setUp() throws Exception {
        wasCurrent = releases.findByIsCurrentTrue();
        owner = new Account();
        owner.setEmail("run-" + System.nanoTime() + "@test.local");
        owner = accounts.save(owner);
        LearnerGroup group = new LearnerGroup();
        group.setOwner(owner);
        group.setContext(LearningContext.FAMILY);
        group.setName("Nhà thử");
        group = groups.save(group);
        slot = new LearnerSlot();
        slot.setGroup(group);
        slot.setDisplayName("Bé Thử");
        slot.setStatus(SlotStatus.ACTIVE);
        slot.setGoalName("Đôi giày đá banh");
        slot = slots.save(slot);
        publish(false);
    }

    /** Các lớp test dùng chung một H2 và xoá sạch bản phát hành: phải dọn hết dòng trỏ vào bản của mình. */
    @AfterEach
    void tearDown() {
        runs.findBySlot_Id(slot.getId()).ifPresent(r -> {
            choices.deleteAll(choices.findByRun_IdOrderByStep(r.getId()));
            runs.delete(r);
        });
        releaseChapters.deleteAll(myReleaseChapters);
        releases.deleteAll(myReleases);
        chapters.deleteAll(myChapters);
        wasCurrent.forEach(r -> r.setCurrent(true));
        releases.saveAll(wasCurrent);
    }

    /** Phát hành bốn chương seed thẳng vào DB. raised: bản sửa, đổi chữ câu hỏi đầu tiên. */
    private void publish(boolean raised) throws Exception {
        List<GameRelease> old = releases.findByIsCurrentTrue();
        old.forEach(r -> r.setCurrent(false));
        releases.saveAll(old);
        GameRelease release = new GameRelease();
        release.setVersion("t" + System.nanoTime() % 1_000_000_000L);
        release.setReleasedAt(Instant.now());
        release.setCurrent(true);
        release = releases.save(release);
        myReleases.add(release);
        JsonNode rules = json.readTree(getClass().getResourceAsStream("/game/rules.json"));
        for (JsonNode c : json.readTree(getClass().getResourceAsStream("/game/games.json")).path("seed")) {
            ObjectNode content = c.deepCopy();
            content.set("rules", rules);
            if (raised) ((ObjectNode) content.path("scenes").get(0)).put("question", "BẢN MỚI");
            Chapter chapter = new Chapter();
            chapter.setCode("T" + System.nanoTime() % 10_000_000L);
            chapter.setChapterNumber(content.path("id").asText().charAt(3) - '0');
            chapter = chapters.save(chapter);
            myChapters.add(chapter);
            ReleaseChapter rc = new ReleaseChapter();
            rc.setRelease(release);
            rc.setChapter(chapter);
            rc.setContent(json.writeValueAsString(content));
            myReleaseChapters.add(releaseChapters.save(rc));
        }
    }

    @Test
    void playsToTheLastNightAndNeverRestarts() throws Exception {
        assertThat(child(get("/api/play/run")).result().isMissingNode()).as("chưa bắt đầu").isTrue();
        assertThat(pick(0, "D01_WORK", "MOM").code()).as("chưa bắt đầu mà bấm").isEqualTo(7005);

        Reply at = child(post("/api/play/run"));
        assertThat(at.result().path("goalName").asText()).isEqualTo("Đôi giày đá banh");
        assertThat(at.result().path("preload")).isNotEmpty();
        assertThat(at.result().toString()).doesNotContain("ASSET_BASE");
        Random random = new Random(7);
        while (!at.result().path("finished").asBoolean()) {
            JsonNode q = at.result().path("question");
            String option = q.path("options").get(random.nextInt(q.path("options").size())).path("id").asText();
            at = pick(at.result().path("step").asInt(), q.path("sceneId").asText(), option);
            assertThat(at.status()).isEqualTo(200);
            assertThat(at.result().toString()).doesNotContain("\"signal\"", "\"measure\"", "\"when\"", "\"if\"");
        }
        assertThat(at.result().path("question").isNull()).isTrue();
        assertThat(child(get("/api/play/run")).result()).as("mở lại máy thấy y như cũ").isEqualTo(at.result());
        assertThat(child(post("/api/play/run")).result()).as("không có chơi lại").isEqualTo(at.result());
        var run = runs.findBySlot_Id(slot.getId()).orElseThrow();
        assertThat(run.getCurrentDay()).isEqualTo(14);
        assertThat(run.getFinishedAt()).isNotNull();
        assertThat(choices.findByRun_IdOrderByStep(run.getId())).hasSize(at.result().path("step").asInt());
        assertThat(pick(at.result().path("step").asInt(), "D14_AGAIN", "SAME").code()).as("xong rồi còn bấm").isEqualTo(7005);
        assertThat(archive.releaseIdsWithRuns()).contains(run.getRelease().getId());
    }

    @Test
    void sameTapSentTwiceAtOnceIsSavedOnce() throws Exception {
        JsonNode start = child(post("/api/play/run")).result();
        String scene = start.path("question").path("sceneId").asText();
        String option = start.path("question").path("options").get(0).path("id").asText();
        List<Reply> replies = atOnce(8, () -> pick(0, scene, option));
        assertThat(replies).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));
        assertThat(replies.stream().map(Reply::result).distinct()).hasSize(1);
        assertThat(savedChoices()).isEqualTo(1);

        String other = start.path("question").path("options").get(1).path("id").asText();
        assertThat(pick(0, scene, other).code()).as("đổi ý").isEqualTo(7005);
        assertThat(pick(1, child(get("/api/play/run")).result().path("question").path("sceneId").asText(), "NOPE").code()).isEqualTo(7006);
        assertThat(savedChoices()).isEqualTo(1);
    }

    @Test
    void startingTwiceAtOnceMakesOneRun() throws Exception {
        List<Reply> replies = atOnce(6, () -> child(post("/api/play/run")));
        assertThat(replies).allSatisfy(r -> assertThat(r.status()).isEqualTo(200));
        assertThat(replies.stream().map(Reply::result).distinct()).hasSize(1);
    }

    @Test
    void newReleaseDoesNotTouchAChildAlreadyPlaying() throws Exception {
        JsonNode start = child(post("/api/play/run")).result();
        publish(true);
        assertThat(child(get("/api/play/run")).result()).isEqualTo(start);
        assertThat(demo("[]").result().path("question").path("text").asText()).as("người mới dùng bản mới").isEqualTo("BẢN MỚI");
    }

    @Test
    void oldGameReleaseMeansPaused() throws Exception {
        for (ReleaseChapter rc : myReleaseChapters) rc.setContent("{\"id\":\"CH01\",\"scenes\":[]}");
        releaseChapters.saveAll(myReleaseChapters);
        assertThat(child(get("/api/play/run")).code()).isEqualTo(7007);
        assertThat(child(post("/api/play/run")).code()).isEqualTo(7007);
        assertThat(demo("[]").code()).isEqualTo(7007);
    }

    @Test
    void goalIsRequiredThenLockedOnceStarted() throws Exception {
        slot.setGoalName(null);
        slots.save(slot);
        assertThat(child(post("/api/play/run")).code()).isEqualTo(7008);

        assertThat(rename("Xe đạp").result().path("goalName").asText()).isEqualTo("Xe đạp");
        assertThat(rename("x".repeat(41)).code()).isEqualTo(1001);
        assertThat(child(post("/api/play/run")).result().path("goalName").asText()).isEqualTo("Xe đạp");

        assertThat(rename("Máy ảnh").code()).isEqualTo(7009);
        assertThat(rename("Xe đạp").result().path("started").asBoolean()).as("giữ nguyên món thì vẫn đổi tên bé được").isTrue();
        JsonNode list = call(get("/api/groups/" + slot.getGroup().getId() + "/slots").with(adult())).result();
        assertThat(list.get(0).path("started").asBoolean()).isTrue();
    }

    @Test
    void guestPlaysDayOneOnlyAndNothingIsSaved() throws Exception {
        long before = choices.count();
        JsonNode at = demo("[]").result();
        List<String> picks = new ArrayList<>();
        while (!at.path("finished").asBoolean()) {
            assertThat(at.path("day").asInt()).isEqualTo(1);
            JsonNode q = at.path("question");
            picks.add("{\"sceneId\":\"" + q.path("sceneId").asText() + "\",\"optionId\":\"" + q.path("options").get(0).path("id").asText() + "\"}");
            at = demo(picks.toString()).result();
        }
        assertThat(picks).isNotEmpty();
        assertThat(at.path("goalName").asText()).isEqualTo("Món em thích");
        assertThat(choices.count()).isEqualTo(before);
        assertThat(demo("[{\"sceneId\":\"D09_SANDAL\",\"optionId\":\"BUY\"}]").code()).isEqualTo(7005);
        assertThat(demo(java.util.Collections.nCopies(21, picks.get(0)).toString()).status()).isEqualTo(400);
        assertThat(call(post("/api/play/demo").contentType(MediaType.APPLICATION_JSON).content("{}")).status()).isEqualTo(400);
    }

    @Test
    void onlyTheChildsOwnTokenOpensTheRun() throws Exception {
        assertThat(call(get("/api/play/run")).status()).isEqualTo(401);
        assertThat(call(get("/api/play/run").with(adult())).status()).isEqualTo(403);
    }

    private long savedChoices() {
        return choices.findByRun_IdOrderByStep(runs.findBySlot_Id(slot.getId()).orElseThrow().getId()).size();
    }

    private static <T> List<T> atOnce(int n, Callable<T> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : pool.invokeAll(java.util.Collections.nCopies(n, call))) out.add(f.get());
            return out;
        } finally {
            pool.shutdown();
        }
    }

    private Reply pick(int step, String scene, String option) throws Exception {
        return child(post("/api/play/choice").contentType(MediaType.APPLICATION_JSON)
                .content("{\"step\":" + step + ",\"sceneId\":\"" + scene + "\",\"optionId\":\"" + option + "\",\"thinkMs\":4000}"));
    }

    private Reply demo(String picks) throws Exception {
        return call(post("/api/play/demo").contentType(MediaType.APPLICATION_JSON).content("{\"choices\":" + picks + "}"));
    }

    private Reply rename(String goal) throws Exception {
        return call(patch("/api/slots/" + slot.getId()).with(adult()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Bé Thử\",\"goalName\":\"" + goal + "\"}"));
    }

    private Reply child(MockHttpServletRequestBuilder req) throws Exception {
        return call(req.with(jwt().jwt(j -> j.subject(slot.getId().toString())).authorities(new SimpleGrantedAuthority("TYP_SLOT"))));
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor adult() {
        UUID id = owner.getId();
        return jwt().jwt(j -> j.subject(id.toString())).authorities(new SimpleGrantedAuthority("TYP_ACCOUNT"));
    }

    private Reply call(MockHttpServletRequestBuilder req) throws Exception {
        var res = mvc.perform(req).andReturn().getResponse();
        JsonNode body = json.readTree(res.getContentAsString(StandardCharsets.UTF_8));
        return new Reply(res.getStatus(), body.path("code").asInt(), body.path("result"));
    }
}
