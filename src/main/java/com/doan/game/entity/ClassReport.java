package com.doan.game.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Nhận xét chung của lớp ở một mốc. milestone (chuỗi): M35 | M70 | M100 | CLOSED; basedOn = số em
 * đã xong lúc viết. Con số của lớp không lưu, luôn cộng từ LearnerReport lúc mở. Ràng buộc:
 * UNIQUE(groupId, milestone)
 */
@Entity
@Table(name = "class_report", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"group_id", "milestone"})
})
@Getter
@Setter
@NoArgsConstructor
public class ClassReport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** LearnerGroup. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "group_id", nullable = false)
    private LearnerGroup group;

    @Column(name = "milestone", length = 8, nullable = false)
    private String milestone;

    @Column(name = "based_on", nullable = false)
    private int basedOn;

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
}
