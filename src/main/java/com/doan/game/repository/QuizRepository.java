package com.doan.game.repository;

import com.doan.game.entity.Quiz;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface QuizRepository extends JpaRepository<Quiz, UUID> {

    /** Đề của một lớp, cả hai kiểu — thứ tự "mới nhất trước" sắp trong service (nháp không có publishedAt). */
    List<Quiz> findByGroup_Id(UUID groupId);

    /** 17/10 (Studio kho câu hỏi): câu đã nằm trong đề đã phát thì khoá nội dung (8009). questionIds là JSON text, tìm chuỗi id. */
    boolean existsByPublishedAtIsNotNullAndQuestionIdsContaining(String questionId);

    /** 16/11 quiz v3: câu của giáo viên đã từng vào đề nào (kể cả nháp) thì xoá chỉ là ẩn (retiredAt), không xoá cứng. */
    boolean existsByQuestionIdsContaining(String questionId);

    /** 16/11 quiz v3: đề đã phát của một giáo viên — đếm usedInPublished cho "Câu của tôi" một lần, không N+1. */
    List<Quiz> findByOwner_IdAndPublishedAtIsNotNull(UUID ownerId);
}
