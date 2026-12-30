package com.doan.game.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Lượt chơi 14 ngày của một bé, ghim vào bản phát hành lúc bắt đầu tới hết tối ngày 14. Xu, khoản
 * treo và nhánh truyện không lưu, luôn tính lại từ GameChoice. currentDay chỉ để hiện danh sách
 * cho nhanh. Ràng buộc: Mỗi bé đúng một lượt, không chơi lại (slotId duy nhất)
 */
@Entity
@Table(name = "game_run")
@Getter
@Setter
@NoArgsConstructor
public class GameRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** LearnerSlot. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "slot_id", nullable = false, unique = true)
    private LearnerSlot slot;

    /** GameRelease. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "release_id", nullable = false)
    private GameRelease release;

    @Column(name = "current_day", nullable = false)
    private int currentDay;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "last_played_at", nullable = false)
    private Instant lastPlayedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;
}
