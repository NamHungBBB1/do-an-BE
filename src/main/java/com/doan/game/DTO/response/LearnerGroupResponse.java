package com.doan.game.DTO.response;

/** slotUsed đếm slot ACTIVE — ARCHIVED / WIPED không ăn chỗ. closedAt null = nhóm đang mở. postTestEnabled: cờ hậu trắc của game cũ, không còn chỗ bật (30/12); giữ tới khi hậu trắc mới được chốt. */
public record LearnerGroupResponse(java.util.UUID id, String name, String context, int slotLimit, int slotUsed, boolean consentConfirmed, java.time.Instant closedAt, boolean postTestEnabled) {
}
