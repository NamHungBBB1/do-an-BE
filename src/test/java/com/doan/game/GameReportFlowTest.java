package com.doan.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.doan.game.entity.Account;
import com.doan.game.entity.ClassReport;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerReport;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.Notification;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.NotificationType;
import com.doan.game.enums.SlotStatus;
import com.doan.game.repository.ClassReportRepository;
import com.doan.game.repository.NotificationRepository;
import com.doan.game.service.AiJobWriter;
import com.doan.game.service.AiTextClient.AiCallException;
import com.doan.game.service.impl.AiJobQueue;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;

/** Báo cáo game 14 ngày qua HTTP, từ lựa chọn cuối tối ngày 14 tới lời viết xong. Bộ viết lời là giả, không gọi AI. */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true")
@AutoConfigureMockMvc
class GameReportFlowTest extends GameFlowBase {

    @Autowired AiJobQueue queue;
    @Autowired ClassReportRepository classReports;
    @Autowired NotificationRepository notifications;

    private final List<UUID> classIds = new ArrayList<>();

    @AfterEach
    void dropClassReports() {
        for (UUID id : classIds) {
            for (ClassReport r : classReports.findByGroup_IdOrderByCreatedAtDesc(id)) {
                classReports.delete(r);
                jobs.deleteById(r.getAiJob().getId());
            }
        }
    }

    @Test
    void parentSeesTheRuleReportAtOnceThenTheWrittenOne() throws Exception {
        assertThat(report(slot).result().path("state").asText()).isEqualTo("NOT_STARTED");
        child(post("/api/play/run"));
        JsonNode playing = report(slot).result();
        assertThat(playing.path("state").asText()).isEqualTo("PLAYING");
        assertThat(playing.path("day").asInt()).isEqualTo(1);
        assertThat(playing.has("sections")).as("đang chơi thì không lộ mục nào").isFalse();
        assertThat(playing.has("coins")).isFalse();

        play(slot, 7);
        JsonNode rule = report(slot).result();
        assertThat(rule.path("state").asText()).isEqualTo("PREPARING");
        assertThat(rule.path("learner").path("displayName").asText()).isEqualTo("Bé Thử");
        assertThat(rule.path("day").asInt()).isEqualTo(14);
        assertThat(rule.path("finishedAt").isMissingNode()).isFalse();
        assertThat(rule.path("overall").path("text").asText()).isNotBlank();
        assertThat(rule.path("sections")).isNotEmpty();
        JsonNode coins = rule.path("coins");
        assertThat(coins.path("goal").asInt()).isEqualTo(100);
        assertThat(coins.path("days")).hasSize(14);
        JsonNode wallet = child(get("/api/play/wallet")).result();
        List<JsonNode> lines = new ArrayList<>();
        for (int i = 0, before = 0; i < 14; i++) {
            JsonNode d = coins.path("days").get(i);
            int day = i + 1;
            assertThat(d.path("day").asInt()).isEqualTo(day);
            assertThat(d.path("end").asInt()).as("ngày " + day).isEqualTo(before + d.path("in").asInt() - d.path("out").asInt());
            before = d.path("end").asInt();
            int in = 0;
            for (JsonNode line : d.path("lines")) {
                assertThat(line.path("day").asInt()).isEqualTo(day);
                assertThat(line.path("title").asText()).isNotBlank();
                in += Math.max(line.path("amount").asInt(), 0);
                lines.add(line);
            }
            assertThat(d.path("in").asInt()).isEqualTo(in);
            if (!d.path("lines").isEmpty()) {
                assertThat(d.path("lines").get(d.path("lines").size() - 1).path("balanceAfter").asInt()).isEqualTo(before);
            }
        }
        assertThat((JsonNode) json.valueToTree(lines)).as("gộp các ngày lại là đúng sổ ví").isEqualTo(wallet.path("lines"));
        assertThat(coins.path("days").get(13).path("end").asInt()).isEqualTo(wallet.path("coins").asInt());
        assertThat(rule.toString()).doesNotContain("ASSET_BASE", "{you}", "aiJob", "thinkMs", "\"signal\"");
        Set<Integer> ids = new HashSet<>();
        rule.path("cards").forEach(c -> ids.add(c.path("id").asInt()));
        rule.path("sections").forEach(s -> s.path("items").forEach(i -> {
            assertThat(i.path("label").asText()).isNotBlank();
            assertThat(i.path("ask").asText()).isNotBlank();
            assertThat(i.path("reason").isNull()).isEqualTo(!"UNSURE".equals(s.path("type").asText()));
            i.path("cards").forEach(c -> assertThat(ids).contains(c.asInt()));
        }));
        rule.path("cards").forEach(c -> assertThat(c.path("line").asText()).contains("on"));
        assertThat(bells()).as("còn đang viết thì chưa báo").isEmpty();

        LearnerReport row = stored(slot);
        assertThat(row.getFacts()).contains("{{ASSET_BASE}}/").doesNotContain("Bé Thử", "Đôi giày đá banh");
        String input = jobs.findById(row.getAiJob().getId()).orElseThrow().getInput();
        assertThat(input).doesNotContain("Bé Thử", "Đôi giày đá banh", "Nhà thử", slot.getId().toString(), "ASSET_BASE");

        JsonNode item = json.readTree(input).path("items").get(0);
        write(row, "{\"overall\":{\"text\":\"Lời chung viết thử.\",\"cards\":[" + item.path("cards").get(0) + "]},\"items\":[{\"measure\":\""
                + item.path("measure").asText() + "\",\"title\":\"Tên mục viết thử\",\"text\":\"Lời mục viết thử.\",\"cards\":[]}]}");
        JsonNode done = report(slot).result();
        assertThat(done.path("state").asText()).isEqualTo("READY");
        assertThat(done.path("overall").path("text").asText()).isEqualTo("Lời chung viết thử.");
        assertThat(done.path("sections").findValuesAsText("title")).contains("Tên mục viết thử");
        assertThat(done.path("sections").findValuesAsText("text")).contains("Lời mục viết thử.");
        assertThat(done.path("cards")).as("lời viết không đổi bằng chứng").isEqualTo(rule.path("cards"));
        assertThat(bells()).hasSize(1);
    }

    @Test
    void whenNothingCanBeWrittenTheRuleReportIsFinalAndTheBellRingsOnce() throws Exception {
        play(slot, 7);
        LearnerReport row = stored(slot);
        String before = report(slot).result().path("overall").toString();
        drain(row, (job, p) -> {
            throw new AiCallException("hỏng hẳn", false, "SAFETY", true);
        });
        JsonNode after = report(slot).result();
        assertThat(after.path("state").asText()).isEqualTo("READY");
        assertThat(after.path("overall").toString()).isEqualTo(before);
        assertThat(stored(slot).getReadyAt()).isNotNull();
        assertThat(bells()).hasSize(1);

        // Lời tới sau khi đã chốt thì bỏ.
        var job = jobs.findById(row.getAiJob().getId()).orElseThrow();
        job.setStatus("QUEUED");
        jobs.save(job);
        write(row, "{\"overall\":{\"text\":\"Tới muộn.\",\"cards\":[]},\"items\":[]}");
        assertThat(report(slot).result().path("overall").toString()).isEqualTo(before);
        assertThat(bells()).hasSize(1);
    }

    @Test
    void missingReportIsRebuiltOnceEvenWhenOpenedTogether() throws Exception {
        play(slot, 11);
        JsonNode first = report(slot).result();
        LearnerReport row = stored(slot);
        learnerReports.delete(row);
        jobs.deleteById(row.getAiJob().getId());

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Callable<Reply> open = () -> report(slot);
            for (Future<Reply> f : pool.invokeAll(java.util.Collections.nCopies(6, open))) {
                assertThat(f.get().status()).isEqualTo(200);
                assertThat(f.get().result().path("cards")).isEqualTo(first.path("cards"));
            }
        } finally {
            pool.shutdown();
        }
        assertThat(stored(slot)).isNotNull();
    }

    @Test
    void classReportWaitsForFiveThenWritesAtEachMilestoneAndAtClosing() throws Exception {
        LearnerGroup room = classroom();
        List<LearnerSlot> kids = new ArrayList<>();
        for (int i = 0; i < 10; i++) kids.add(kid(room, "Em " + (char) ('A' + i)));
        for (int i = 0; i < 4; i++) play(kids.get(i), i);
        child(kids.get(9), post("/api/play/run"));

        JsonNode waiting = classReport(room).result();
        assertThat(waiting.path("state").asText()).isEqualTo("WAITING");
        assertThat(waiting.path("progress").toString()).isEqualTo("{\"finished\":4,\"playing\":1,\"notStarted\":5}");
        assertThat(waiting.has("measures")).isFalse();
        assertThat(waiting.path("learners")).hasSize(10);
        assertThat(classReports.findByGroup_IdOrderByCreatedAtDesc(room.getId())).isEmpty();

        play(kids.get(4), 4);
        JsonNode rule = classReport(room).result();
        assertThat(rule.path("state").asText()).isEqualTo("PREPARING");
        assertThat(rule.path("overall").path("basedOn").asInt()).isEqualTo(5);
        assertThat(rule.path("overall").path("text").asText()).isNotBlank();
        assertThat(rule.path("measures")).hasSize(14).allSatisfy(m -> assertThat(m.path("both").asInt() + m.path("mixed").asInt()
                + m.path("neither").asInt() + m.path("unsure").asInt()).isEqualTo(5));
        ClassReport m35 = latest(room, 1);
        assertThat(m35.getMilestone()).isEqualTo("M35");
        String input = jobs.findById(m35.getAiJob().getId()).orElseThrow().getInput();
        assertThat(input).doesNotContain("Em A", kids.get(0).getId().toString(), room.getName(), "https://");

        drain(m35.getAiJob().getId(), writes("{\"text\":\"Lời lớp viết thử.\",\"measures\":[\"STATUS\",\"HONESTY\"]}"));
        play(kids.get(5), 5);
        JsonNode written = classReport(room).result();
        assertThat(written.path("state").asText()).isEqualTo("READY");
        assertThat(written.path("overall").toString()).isEqualTo("{\"text\":\"Lời lớp viết thử.\",\"basedOn\":5}");
        assertThat(written.path("progress").path("finished").asInt()).as("số tính lúc mở").isEqualTo(6);
        assertThat(written.toString()).doesNotContain("milestone", "M35", "aiJob");
        latest(room, 1); // giữa hai mốc không viết lại

        // Bé trong lớp có lời như bé ở nhà, nhưng chuông chỉ báo giáo viên một dòng của lớp.
        assertThat(report(kids.get(0)).result().path("cards").get(0).path("line").asText()).contains("em ");
        drain(stored(kids.get(0)), writes("{\"overall\":{\"text\":\"Riêng.\",\"cards\":[]},\"items\":[]}"));
        assertThat(bells()).singleElement().satisfies(n -> assertThat(n.getActionResourceId()).isEqualTo(room.getId()));

        assertThat(call(post("/api/groups/" + room.getId() + "/close").with(adult())).status()).isEqualTo(200);
        ClassReport closing = latest(room, 2);
        assertThat(closing.getMilestone()).isEqualTo("CLOSED");
        assertThat(closing.getBasedOn()).isEqualTo(6);
        JsonNode closed = classReport(room).result();
        assertThat(closed.path("state").asText()).isEqualTo("PREPARING");
        assertThat(closed.path("overall").path("text").asText()).as("đang viết bản mới vẫn hiện bản cũ").isEqualTo("Lời lớp viết thử.");
        assertThat(closed.path("learners").findValuesAsText("state")).contains("STOPPED", "NOT_STARTED").doesNotContain("PLAYING");
        assertThat(report(kids.get(9)).result().path("state").asText()).isEqualTo("STOPPED");
        latest(room, 2);
    }

    @Test
    void onlyTheGroupOwnerReadsReportsAndDeletedChildStaysNameless() throws Exception {
        play(slot, 3);
        UUID group = slot.getGroup().getId();
        Account mine = owner;
        Account stranger = new Account();
        stranger.setEmail("run-la-" + System.nanoTime() + "@test.local");
        owner = accounts.save(stranger);
        assertThat(report(slot)).satisfies(r -> assertThat(List.of(r.status(), r.code())).isEqualTo(List.of(403, 3004)));
        assertThat(call(get("/api/groups/" + group + "/report").with(adult())).code()).isEqualTo(3004);
        owner = mine;
        assertThat(child(get("/api/slots/" + slot.getId() + "/report")).code()).as("token của bé").isEqualTo(3004);
        assertThat(call(get("/api/slots/" + UUID.randomUUID() + "/report").with(adult())).code()).isEqualTo(3007);
        assertThat(call(get("/api/groups/" + UUID.randomUUID() + "/report").with(adult())).code()).isEqualTo(1003);
        assertThat(call(get("/api/groups/" + group + "/report").with(adult())).code()).as("nhóm gia đình").isEqualTo(1001);

        JsonNode before = report(slot).result();
        assertThat(call(delete("/api/slots/" + slot.getId()).with(adult())).status()).isEqualTo(200);
        JsonNode after = report(slot).result();
        assertThat(after.path("learner").hasNonNull("displayName")).isFalse();
        assertThat(after.path("cards")).isEqualTo(before.path("cards"));
    }

    // ------------------------------------------------------------------ dựng dữ liệu

    private void play(LearnerSlot who, int seed) throws Exception {
        Reply at = child(who, post("/api/play/run"));
        Random random = new Random(seed);
        while (!at.result().path("finished").asBoolean()) {
            JsonNode q = at.result().path("question");
            at = pick(who, at.result().path("step").asInt(), q.path("sceneId").asText(),
                    q.path("options").get(random.nextInt(q.path("options").size())).path("id").asText());
            assertThat(at.status()).isEqualTo(200);
        }
    }

    private LearnerGroup classroom() {
        LearnerGroup g = new LearnerGroup();
        g.setOwner(owner);
        g.setContext(LearningContext.CLASS);
        g.setOpenContext(LearningContext.CLASS);
        g.setName("Lớp thử");
        g.setOpenedAt(Instant.now());
        g = groups.save(g);
        classIds.add(g.getId());
        return g;
    }

    private LearnerSlot kid(LearnerGroup g, String name) {
        LearnerSlot s = new LearnerSlot();
        s.setGroup(g);
        s.setDisplayName(name);
        s.setStatus(SlotStatus.ACTIVE);
        s.setGoalName("Quả bóng");
        s.setCreatedAt(Instant.now());
        return slots.save(s);
    }

    private Reply report(LearnerSlot s) throws Exception {
        return call(get("/api/slots/" + s.getId() + "/report").with(adult()));
    }

    private Reply classReport(LearnerGroup g) throws Exception {
        return call(get("/api/groups/" + g.getId() + "/report").with(adult()));
    }

    private LearnerReport stored(LearnerSlot s) {
        return learnerReports.findByRun_Id(runs.findBySlot_Id(s.getId()).orElseThrow().getId()).orElseThrow();
    }

    private ClassReport latest(LearnerGroup g, int expectedRows) {
        List<ClassReport> rows = classReports.findByGroup_IdOrderByCreatedAtDesc(g.getId());
        assertThat(rows).hasSize(expectedRows);
        return rows.get(0);
    }

    private List<Notification> bells() {
        return notifications.findByRecipient_Id(owner.getId(), PageRequest.of(0, 20)).getContent().stream()
                .filter(n -> n.getType() == NotificationType.REPORT_READY).toList();
    }

    private void write(LearnerReport row, String words) {
        drain(row, writes(words));
    }

    private void drain(LearnerReport row, AiJobWriter writer) {
        drain(row.getAiJob().getId(), writer);
    }

    /** Chỉ việc của ca này dùng writer được giao; việc của lớp test khác trong cùng hàng chờ thì trả lỗi hẳn. */
    private void drain(UUID jobId, AiJobWriter writer) {
        for (int i = 0; i < 60 && !Set.of("DONE", "FAILED").contains(jobs.findById(jobId).orElseThrow().getStatus()); i++) {
            queue.runOnce((job, p) -> {
                if (job.getId().equals(jobId)) return writer.write(job, p);
                throw new AiCallException("việc của ca khác", false, "OTHER", true);
            });
        }
        assertThat(jobs.findById(jobId).orElseThrow().getStatus()).isIn("DONE", "FAILED");
    }

    private static AiJobWriter writes(String words) {
        return (job, p) -> new AiJobWriter.Output(words, 1, "GEMINI", "k", "m", "days-1");
    }
}
