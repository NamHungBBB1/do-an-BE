package com.doan.game.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Báo cáo của một lượt chơi xong. facts = kết quả bộ luật lúc bé chơi xong (các mục, các lần chọn,
 * chuyện bé nhớ nhất), words = lời đã kiểm, trống là dùng lời theo luật. Không chứa tên bé hay tên
 * món mục tiêu. state (chuỗi): PREPARING | READY. Ràng buộc: Mỗi lượt chơi xong một báo cáo (runId
 * duy nhất) · facts chụp một lần, không tính lại
 */
@Entity
@Table(name = "learner_report")
@Getter
@Setter
@NoArgsConstructor
public class LearnerReport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** GameRun. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false, unique = true)
    private GameRun run;

    @Column(name = "facts", columnDefinition = "text", nullable = false)
    private String facts;

    @Column(name = "words", columnDefinition = "text")
    private String words;

    @Column(name = "state", length = 16, nullable = false)
    private String state;

    /** AiJob. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "ai_job_id", nullable = true)
    private AiJob aiJob;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "ready_at")
    private Instant readyAt;
}
