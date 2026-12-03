package com.doan.game.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Thời hạn lưu trữ do admin chỉnh trên web (một dòng): số ngày trước khi cất ảnh / giọng / bản
 * phát hành không dùng, số ngày báo trước, số bản phát hành mới nhất luôn giữ. NULL = mặc định của
 * máy chủ. Ràng buộc: Một dòng duy nhất · NULL = mặc định của máy chủ
 */
@Entity
@Table(name = "archive_setting")
@Getter
@Setter
@NoArgsConstructor
public class ArchiveSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "image_days")
    private Integer imageDays;

    @Column(name = "audio_days")
    private Integer audioDays;

    @Column(name = "release_days")
    private Integer releaseDays;

    @Column(name = "warn_asset_days")
    private Integer warnAssetDays;

    @Column(name = "warn_release_days")
    private Integer warnReleaseDays;

    @Column(name = "keep_releases")
    private Integer keepReleases;

    @Column(name = "updated_at")
    private Instant updatedAt;

    /** Account. Khoá ngoại thật, không phải một chuỗi id rời. */
    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "updated_by_id", nullable = true)
    private Account updatedBy;
}
