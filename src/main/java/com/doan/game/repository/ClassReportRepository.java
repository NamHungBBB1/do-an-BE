package com.doan.game.repository;

import com.doan.game.entity.ClassReport;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Có ruột (30/12, báo cáo game 14 ngày): bộ sinh khung giữ nguyên tệp này. */
@Repository
public interface ClassReportRepository extends JpaRepository<ClassReport, UUID> {

    /** Bản mới nhất trước. */
    List<ClassReport> findByGroup_IdOrderByCreatedAtDesc(UUID groupId);

    Optional<ClassReport> findByAiJob_Id(UUID jobId);
}
