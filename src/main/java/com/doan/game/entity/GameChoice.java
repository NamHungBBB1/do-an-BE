package com.doan.game.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Một lựa chọn đã nhận. coinsAfter chỉ để phát hiện tính lệch, không phải số dư; thinkMs trống là
 * không đo được thời gian nghĩ. Ràng buộc: UNIQUE(runId, step) · UNIQUE(runId, sceneId) · Chỉ
 * thêm, không sửa, không xoá
 */
@Entity
@Table(name = "game_choice", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"run_id", "step"}),
    @UniqueConstraint(columnNames = {"run_id", "scene_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class GameChoice {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** GameRun. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private GameRun run;

    @Column(name = "step", nullable = false)
    private int step;

    @Column(name = "scene_id", length = 64, nullable = false)
    private String sceneId;

    @Column(name = "option_id", length = 64, nullable = false)
    private String optionId;

    @Column(name = "coins_after", nullable = false)
    private int coinsAfter;

    @Column(name = "think_ms")
    private Integer thinkMs;

    @Column(name = "chosen_at", nullable = false)
    private Instant chosenAt;
}
