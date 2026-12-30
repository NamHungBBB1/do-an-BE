package com.doan.game.repository;

import com.doan.game.entity.LearnerReport;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Có ruột (30/12, báo cáo game 14 ngày): bộ sinh khung giữ nguyên tệp này. */
@Repository
public interface LearnerReportRepository extends JpaRepository<LearnerReport, UUID> {

    Optional<LearnerReport> findByRun_Id(UUID runId);

    List<LearnerReport> findByRun_IdIn(Collection<UUID> runIds);

    Optional<LearnerReport> findByAiJob_Id(UUID jobId);
}
