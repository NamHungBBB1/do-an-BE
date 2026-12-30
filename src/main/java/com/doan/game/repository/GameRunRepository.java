package com.doan.game.repository;

import com.doan.game.entity.GameRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Có ruột (30/12, game 14 ngày): bộ sinh khung giữ nguyên tệp này. */
@Repository
public interface GameRunRepository extends JpaRepository<GameRun, UUID> {

    Optional<GameRun> findBySlot_Id(UUID slotId);

    boolean existsBySlot_Id(UUID slotId);

    java.util.List<GameRun> findBySlot_IdIn(java.util.Collection<UUID> slotIds);

    /** Lượt chơi của cả nhóm, một câu; đọc {@code getSlot().getId()} không nạp slot. */
    java.util.List<GameRun> findBySlot_Group_Id(UUID groupId);

    /** Số bé đã chơi xong 14 ngày, trừ bé đã xoá. */
    @Query("select count(r) from GameRun r where r.slot.group.id = :groupId and r.finishedAt is not null and r.slot.status <> :wiped")
    long countFinished(@Param("groupId") UUID groupId, @Param("wiped") com.doan.game.enums.SlotStatus wiped);

    /** Các bé trong nhóm đã bắt đầu chơi — một câu cho cả danh sách slot. */
    @Query("select r.slot.id from GameRun r where r.slot.group.id = :groupId")
    Set<UUID> findStartedSlotIds(@Param("groupId") UUID groupId);
}
