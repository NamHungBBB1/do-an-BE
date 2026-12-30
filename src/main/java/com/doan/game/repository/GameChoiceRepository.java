package com.doan.game.repository;

import com.doan.game.entity.GameChoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** Có ruột (30/12, game 14 ngày): bộ sinh khung giữ nguyên tệp này. */
@Repository
public interface GameChoiceRepository extends JpaRepository<GameChoice, UUID> {

    List<GameChoice> findByRun_IdOrderByStep(UUID runId);
}
