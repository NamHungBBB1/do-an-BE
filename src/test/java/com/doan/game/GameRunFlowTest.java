package com.doan.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.doan.game.entity.ReleaseChapter;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

/** Game 14 ngày qua HTTP: bắt đầu, bấm, gửi lại, hai lần bấm cùng lúc, đổi bản giữa chừng, món mục tiêu, khách chơi thử. */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true")
@AutoConfigureMockMvc
class GameRunFlowTest extends GameFlowBase {

    @Test
    void playsToTheLastNightAndNeverRestarts() throws Exception {
        assertThat(child(get("/api/play/run")).result().isMissingNode()).as("chưa bắt đầu").isTrue();
        assertThat(child(get("/api/play/wallet")).result().isMissingNode()).as("chưa bắt đầu thì chưa có ví").isTrue();
        assertThat(pick(0, "D01_WORK", "MOM").code()).as("chưa bắt đầu mà bấm").isEqualTo(7005);

        Reply at = child(post("/api/play/run"));
        assertThat(child(get("/api/learner/dashboard")).result().path("progress").path("day").asInt()).isEqualTo(1);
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
        JsonNode wallet = child(get("/api/play/wallet")).result();
        int balance = 0;
        for (JsonNode line : wallet.path("lines")) {
            balance += line.path("amount").asInt();
            assertThat(line.path("balanceAfter").asInt()).as("ngày " + line.path("day")).isEqualTo(balance);
        }
        assertThat(wallet.path("coins").asInt()).as("ví bằng tổng sổ").isEqualTo(balance).isEqualTo(at.result().path("coins").asInt());
        assertThat(child(get("/api/play/run")).result()).as("mở lại máy thấy y như cũ").isEqualTo(at.result());
        assertThat(child(post("/api/play/run")).result()).as("không có chơi lại").isEqualTo(at.result());
        var run = runs.findBySlot_Id(slot.getId()).orElseThrow();
        assertThat(run.getCurrentDay()).isEqualTo(14);
        assertThat(run.getFinishedAt()).isNotNull();
        JsonNode progress = child(get("/api/learner/dashboard")).result().path("progress");
        assertThat(progress.path("day").asInt()).isEqualTo(14);
        assertThat(progress.path("finished").asBoolean()).isTrue();
        assertThat(progress.path("lastPlayedAt").isNull()).isFalse();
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
}
