package com.doan.game.repository;

import com.doan.game.entity.ArchiveSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface ArchiveSettingRepository extends JpaRepository<ArchiveSetting, UUID> {
}
