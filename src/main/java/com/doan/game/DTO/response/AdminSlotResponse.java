package com.doan.game.DTO.response;

/** Slot của một tài khoản cho màn admin (25/10): KHÔNG có tên, mã đăng nhập, huy hiệu của trẻ — chỉ trạng thái và chơi tới ngày mấy (chưa chơi: day và lastPlayedAt null). */
public record AdminSlotResponse(java.util.UUID id, java.util.UUID groupId, String context, String status, boolean locked, java.time.Instant createdAt, Integer day, boolean finished, java.time.Instant lastPlayedAt) {
}
