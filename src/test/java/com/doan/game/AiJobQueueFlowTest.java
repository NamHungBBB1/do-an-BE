package com.doan.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.doan.game.entity.AiJob;
import com.doan.game.repository.AiJobRepository;
import com.doan.game.service.AiJobWriter;
import com.doan.game.service.AiTextClient;
import com.doan.game.service.impl.AiJobQueue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Luật đếm của hàng chờ AI, không phụ thuộc loại báo cáo: hết lượt, lùi giờ, việc kẹt, gom lô, quá hạn, trang admin. Chuyển nguyên từ
 * hai lớp test báo cáo của game cũ. Writer là giả, không gọi AI.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AiJobQueueFlowTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-10-02T03:00:00Z"), ZoneOffset.UTC);

    @Autowired MockMvc mvc;
    @Autowired AiJobRepository jobRepo;
    @Autowired AiJobQueue queue;

    /** Các ca đếm số lần gọi nên hàng chờ phải trống: H2 dùng chung với lớp test khác. */
    @BeforeEach
    void emptyQueue() {
        jobRepo.findAll().stream().filter(j -> !Set.of("DONE", "FAILED").contains(j.getStatus())).forEach(j -> {
            j.setStatus("FAILED");
            jobRepo.save(j);
        });
    }

    /** Hết lượt: WAITING_RETRY, không tính lần thử, dừng cả lô (writer gọi đúng một lần), việc sau cũng hẹn lại. */
    @Test
    void quotaReschedulesWithoutCountingAndStopsTheBatch() {
        AiJob first = oldJob(1, "QUEUED", null);
        AiJob second = oldJob(2, "QUEUED", null);
        AtomicInteger calls = new AtomicInteger();
        queue.runOnce((job, progress) -> {
            calls.incrementAndGet();
            throw new AiTextClient.AiCallException("429 het luot", true);
        });
        assertThat(calls.get()).isEqualTo(1);
        Instant now = Instant.now(FIXED_CLOCK);
        for (AiJob j : List.of(first, second)) {
            AiJob after = jobRepo.findById(j.getId()).orElseThrow();
            assertThat(after.getStatus()).isEqualTo("WAITING_RETRY");
            assertThat(after.getAttempts()).isZero();
            assertThat(after.getLastErrorCode()).isEqualTo("QUOTA");
            assertThat(after.getNextAttemptAt()).isAfter(now).isBeforeOrEqualTo(now.plus(Duration.ofMinutes(15)));
            assertThat(after.getLockedAt()).isNull();
        }
    }

    /** Lỗi thường: lùi 30 s / 2 phút / 10 phút, lỗi lần thứ 4 → FAILED. */
    @Test
    void ordinaryFailuresBackOffThenFail() {
        AiJob job = oldJob(3, "QUEUED", null);
        AiJobWriter broken = (j, progress) -> {
            throw new AiTextClient.AiCallException("503", false);
        };
        Instant now = Instant.now(FIXED_CLOCK);
        List<Duration> waits = List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10));
        for (int i = 0; i < 3; i++) {
            queue.runOnce(broken);
            AiJob after = jobRepo.findById(job.getId()).orElseThrow();
            assertThat(after.getStatus()).isEqualTo("WAITING_RETRY");
            assertThat(after.getAttempts()).isEqualTo(i + 1);
            assertThat(after.getLastErrorCode()).isEqualTo("AI_ERROR");
            assertThat(after.getNextAttemptAt()).isEqualTo(now.plus(waits.get(i)));
            makeDue(job.getId());
        }
        queue.runOnce(broken);
        AiJob failed = jobRepo.findById(job.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getAttempts()).isEqualTo(4);
    }

    /** RUNNING kẹt quá 5 phút (máy khởi động lại) → về hàng chờ và được chạy lại. */
    @Test
    void staleRunningJobIsRequeued() {
        AiJob stale = oldJob(4, "RUNNING", Instant.now(FIXED_CLOCK).minus(Duration.ofMinutes(6)));
        AiJob fresh = oldJob(5, "RUNNING", Instant.now(FIXED_CLOCK).minus(Duration.ofMinutes(1)));
        queue.runOnce((job, progress) -> new AiJobWriter.Output("ok", 1, "GEMINI", "k", "m", "p"));
        assertThat(jobRepo.findById(stale.getId()).orElseThrow().getStatus()).isEqualTo("DONE");
        assertThat(jobRepo.findById(fresh.getId()).orElseThrow().getStatus()).isEqualTo("RUNNING");
    }

    // ------------------------------------------------------------------ 5. trang admin
    /** Admin xem việc AI: lọc status, chi tiết; không bao giờ có gói input. Người lớn thường → 403. */
    @Test
    void adminSeesJobsWithoutInput() throws Exception {
        AiJob job = oldJob(6, "FAILED", null);
        RequestPostProcessor admin = jwt().jwt(t -> t.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("SCOPE_ADMIN"));
        String list = mvc.perform(get("/api/admin/ai-jobs").param("status", "FAILED").param("size", "100").with(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(list).contains(job.getId().toString()).doesNotContain("\"input\"").doesNotContain("goi-mat");
        String one = mvc.perform(get("/api/admin/ai-jobs/" + job.getId()).with(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode r = JSON.readTree(one).path("result");
        assertThat(r.path("status").asText()).isEqualTo("FAILED");
        assertThat(r.path("inputHash").asText()).isEqualTo(job.getInputHash());
        assertThat(r.has("input")).isFalse();
        mvc.perform(get("/api/admin/ai-jobs").with(jwt().jwt(t -> t.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("SCOPE_PARENT")))).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ hàng chờ

    /** Việc tự dựng, createdAt 1970 + n giây → luôn đứng đầu lô, không bị việc của lớp khác chen. */
    private AiJob oldJob(int n, String status, Instant lockedAt) {
        AiJob job = new AiJob();
        job.setKind("LEARNER_REPORT");
        job.setInput("{\"goi-mat\":" + n + "}");
        job.setInputHash("test-" + UUID.randomUUID());
        job.setStatus(status);
        job.setAttempts(0);
        job.setTier(1);
        job.setLockedAt(lockedAt);
        // Cũ nhất hàng (trước mọi việc tạo lúc FIXED_CLOCK) nhưng trong 24 giờ — quá 24 giờ thì hàng chờ dừng việc (EXPIRED).
        job.setCreatedAt(Instant.now(FIXED_CLOCK).minusSeconds(3600).plusSeconds(n * 10L + System.nanoTime() % 10));
        return jobRepo.save(job);
    }

    private void makeDue(UUID id) {
        AiJob job = jobRepo.findById(id).orElseThrow();
        job.setNextAttemptAt(Instant.now(FIXED_CLOCK));
        jobRepo.save(job);
    }

    /**
     * Ba việc cùng ngăn → một lần writeBatch; một bài bị loại → chỉ việc đó lỗi (attempts 1), lượt sau gửi LẺ (write).
     */
    @Test
    void batchOneCallThenRejectedItemGoesSingle() {
        String lane = "LEARNER_REPORT";
        List<AiJob> mine = List.of(laneJob(lane), laneJob(lane), laneJob(lane));
        Set<UUID> ids = Set.of(mine.get(0).getId(), mine.get(1).getId(), mine.get(2).getId());
        UUID bad = mine.get(1).getId();
        List<List<UUID>> batches = new CopyOnWriteArrayList<>();
        List<UUID> singles = new CopyOnWriteArrayList<>();
        AiJobWriter writer = new AiJobWriter() {
            @Override
            public Output write(AiJob job, Progress progress) {
                singles.add(job.getId());
                return new Output("bài lẻ", 1, "GEMINI", "k", "m", "p");
            }

            @Override
            public BatchResult writeBatch(List<AiJob> jobs, Progress progress) {
                batches.add(jobs.stream().map(AiJob::getId).toList());
                Map<UUID, Output> ok = new java.util.LinkedHashMap<>();
                Map<UUID, AiTextClient.AiCallException> errors = new java.util.LinkedHashMap<>();
                for (AiJob j : jobs) {
                    if (j.getId().equals(bad)) {
                        errors.put(j.getId(), new AiTextClient.AiCallException("TOO_LONG: 200 > 180", false,
                                "REJECTED_OUTPUT", false));
                    } else {
                        ok.put(j.getId(), new Output("bài lô", 1, "GEMINI", "k", "m", "p"));
                    }
                }
                return new BatchResult(ok, errors, List.of());
            }
        };
        for (int i = 0; i < 20 && !ids.stream().allMatch(id -> stateOf(id).equals("DONE")
                || (id.equals(bad) && !stateOf(id).equals("QUEUED"))); i++) {
            queue.runOnce(writer);
        }
        assertThat(batches).anySatisfy(b -> assertThat(b).containsAll(ids));
        assertThat(stateOf(mine.get(0).getId())).isEqualTo("DONE");
        assertThat(stateOf(mine.get(2).getId())).isEqualTo("DONE");
        AiJob rejected = jobRepo.findById(bad).orElseThrow();
        assertThat(rejected.getStatus()).isEqualTo("WAITING_RETRY");
        assertThat(rejected.getAttempts()).isEqualTo(1);
        assertThat(rejected.getLastErrorCode()).isEqualTo("REJECTED_OUTPUT");
        assertThat(rejected.getBatchId()).isNotNull();
        // Admin theo dõi lô: 2 đạt, 1 bị loại; việc bị loại sẽ gửi lẻ; không lộ gói / bài.
        var view = queue.batch(rejected.getBatchId());
        assertThat(view.items()).extracting("aiJobId").containsAll(ids);
        assertThat(view.passed()).isGreaterThanOrEqualTo(2);
        assertThat(view.rejected()).isGreaterThanOrEqualTo(1);
        assertThat(view.items()).filteredOn(it -> it.aiJobId().equals(bad))
                .singleElement().satisfies(it -> {
                    assertThat(it.next()).isEqualTo("SINGLE_RETRY");
                    assertThat(it.rejectedRule()).startsWith("TOO_LONG");
                });

        rejected.setNextAttemptAt(Instant.now(FIXED_CLOCK).minusSeconds(1));
        jobRepo.save(rejected);
        for (int i = 0; i < 20 && !stateOf(bad).equals("DONE"); i++) {
            queue.runOnce(writer);
        }
        assertThat(stateOf(bad)).isEqualTo("DONE");
        assertThat(singles).contains(bad);
    }

    /**
     * Soát PR #77 (lỗi 1): lô ném lỗi không phải AiCallException (vd giải mã khoá hỏng) → mọi việc tính một lần thử và
     * chờ gửi lẻ, KHÔNG đứng RUNNING rồi quay vòng tới 24 giờ.
     */
    @Test
    void batchUnexpectedErrorDoesNotStrandJobs() {
        List<AiJob> mine = List.of(laneJob("CLASS_REPORT"), laneJob("CLASS_REPORT"));
        AiJobWriter boom = new AiJobWriter() {
            @Override
            public Output write(AiJob job, Progress progress) {
                throw new IllegalStateException("khoa hong");
            }

            @Override
            public BatchResult writeBatch(List<AiJob> jobs, Progress progress) {
                throw new IllegalStateException("khoa hong");
            }
        };
        for (int i = 0; i < 20 && mine.stream().anyMatch(j -> stateOf(j.getId()).equals("QUEUED")); i++) {
            queue.runOnce(boom);
        }
        for (AiJob j : mine) {
            AiJob after = jobRepo.findById(j.getId()).orElseThrow();
            assertThat(after.getStatus()).isEqualTo("WAITING_RETRY");
            assertThat(after.getAttempts()).isEqualTo(1);
            assertThat(after.getLockedAt()).isNull();
        }
    }

    /** Việc chờ quá 24 giờ → FAILED mã EXPIRED (bản theo luật), không kẹt mãi (rà rủi ro nhóm 1 #6). */
    @Test
    void jobsWaitingOverADayExpire() {
        AiJob old = laneJob("LEARNER_REPORT");
        old.setCreatedAt(Instant.now(FIXED_CLOCK).minus(Duration.ofHours(25)));
        old.setStatus("WAITING_RETRY");
        old.setNextAttemptAt(Instant.now(FIXED_CLOCK).plus(Duration.ofMinutes(10)));
        jobRepo.save(old);
        queue.runOnce((job, p) -> new AiJobWriter.Output("x", 1, "GEMINI", "k", "m", "p"));
        AiJob after = jobRepo.findById(old.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getLastErrorCode()).isEqualTo("EXPIRED");
    }

    private String stateOf(UUID id) {
        return jobRepo.findById(id).orElseThrow().getStatus();
    }

    private AiJob laneJob(String lane) {
        AiJob job = new AiJob();
        job.setKind(lane);
        job.setLane(lane);
        job.setInput("{\"kind\":\"FINAL\",\"n\":" + System.nanoTime() + "}");
        job.setInputHash("test-" + UUID.randomUUID());
        job.setStatus("QUEUED");
        job.setAttempts(0);
        job.setTier(1);
        // Cũ nhất hàng để lượt kế lấy đúng các việc này trước việc của test khác.
        job.setCreatedAt(Instant.now(FIXED_CLOCK).minus(Duration.ofHours(20)).plusNanos(System.nanoTime() % 1000));
        return jobRepo.save(job);
    }

    @TestConfiguration
    static class TestConfig {

        @Bean
        @Primary
        Clock testClock() {
            return FIXED_CLOCK;
        }
    }
}
