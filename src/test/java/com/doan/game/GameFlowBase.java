package com.doan.game;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.doan.game.entity.Account;
import com.doan.game.entity.Chapter;
import com.doan.game.entity.GameRelease;
import com.doan.game.entity.GameRun;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.ReleaseChapter;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.SlotStatus;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AiJobRepository;
import com.doan.game.repository.ArchiveItemRepository;
import com.doan.game.repository.ChapterRepository;
import com.doan.game.repository.GameChoiceRepository;
import com.doan.game.repository.GameReleaseRepository;
import com.doan.game.repository.GameRunRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerReportRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.ReleaseChapterRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Khung chung cho test game 14 ngày qua HTTP: một bé trong một nhóm, bốn chương seed phát hành thẳng vào DB, dọn sạch sau mỗi ca. */
abstract class GameFlowBase {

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
    @Autowired LearnerReportRepository learnerReports;
    @Autowired AiJobRepository jobs;

    final List<ReleaseChapter> myReleaseChapters = new ArrayList<>();
    private final List<GameRelease> myReleases = new ArrayList<>();
    private final List<Chapter> myChapters = new ArrayList<>();
    private List<GameRelease> wasCurrent;
    Account owner;
    LearnerSlot slot;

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
        List<UUID> mine = myReleases.stream().map(GameRelease::getId).toList();
        for (GameRun r : runs.findAll()) {
            if (!mine.contains(r.getRelease().getId())) continue;
            learnerReports.findByRun_Id(r.getId()).ifPresent(x -> {
                learnerReports.delete(x);
                if (x.getAiJob() != null) jobs.deleteById(x.getAiJob().getId());
            });
            choices.deleteAll(choices.findByRun_IdOrderByStep(r.getId()));
            runs.delete(r);
        }
        releaseChapters.deleteAll(myReleaseChapters);
        releases.deleteAll(myReleases);
        chapters.deleteAll(myChapters);
        wasCurrent.forEach(r -> r.setCurrent(true));
        releases.saveAll(wasCurrent);
    }

    /** Phát hành bốn chương seed thẳng vào DB. raised: bản sửa, đổi chữ câu hỏi đầu tiên. */
    void publish(boolean raised) throws Exception {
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

    Reply pick(int step, String scene, String option) throws Exception {
        return pick(slot, step, scene, option);
    }

    Reply pick(LearnerSlot who, int step, String scene, String option) throws Exception {
        return child(who, post("/api/play/choice").contentType(MediaType.APPLICATION_JSON)
                .content("{\"step\":" + step + ",\"sceneId\":\"" + scene + "\",\"optionId\":\"" + option + "\",\"thinkMs\":4000}"));
    }

    Reply demo(String picks) throws Exception {
        return call(post("/api/play/demo").contentType(MediaType.APPLICATION_JSON).content("{\"choices\":" + picks + "}"));
    }

    Reply rename(String goal) throws Exception {
        return call(patch("/api/slots/" + slot.getId()).with(adult()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Bé Thử\",\"goalName\":\"" + goal + "\"}"));
    }

    Reply child(MockHttpServletRequestBuilder req) throws Exception {
        return child(slot, req);
    }

    Reply child(LearnerSlot who, MockHttpServletRequestBuilder req) throws Exception {
        return call(req.with(jwt().jwt(j -> j.subject(who.getId().toString())).authorities(new SimpleGrantedAuthority("TYP_SLOT"))));
    }

    org.springframework.test.web.servlet.request.RequestPostProcessor adult() {
        UUID id = owner.getId();
        return jwt().jwt(j -> j.subject(id.toString())).authorities(new SimpleGrantedAuthority("TYP_ACCOUNT"));
    }

    Reply call(MockHttpServletRequestBuilder req) throws Exception {
        var res = mvc.perform(req).andReturn().getResponse();
        JsonNode body = json.readTree(res.getContentAsString(StandardCharsets.UTF_8));
        return new Reply(res.getStatus(), body.path("code").asInt(), body.path("result"));
    }
}
