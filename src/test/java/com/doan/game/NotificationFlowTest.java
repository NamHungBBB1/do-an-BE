package com.doan.game;

import com.doan.game.entity.Account;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.entity.Quiz;
import com.doan.game.entity.QuizResult;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.NotificationType;
import com.doan.game.enums.QuizKind;
import com.doan.game.enums.SlotStatus;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.NotificationRepository;
import com.doan.game.repository.QuizRepository;
import com.doan.game.repository.QuizResultRepository;
import com.doan.game.service.NotificationService;
import com.doan.game.service.PushMessage;
import com.doan.game.service.PushNotifier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Chuông thông báo học tập (24/11/2026): dòng của phụ huynh theo từng trẻ, dòng gộp của giáo viên
 * theo lớp + báo cáo/đề, chống trùng, đọc / đọc tất cả, và không đọc hộ người khác.
 *
 * Dựng thẳng account/nhóm/slot/đề qua repository rồi gọi service móc sự kiện — phần nối vào luồng
 * chơi/nộp bài đã có test riêng (GameReportFlowTest, QuizFlowTest) chạy qua đúng các chỗ móc này.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class NotificationFlowTest {

    private static final Instant START = Instant.parse("2026-11-24T02:00:00Z");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private NotificationService notifications;
    @Autowired
    private NotificationRepository notificationRepo;
    @Autowired
    private AccountRepository accountRepo;
    @Autowired
    private LearnerGroupRepository groupRepo;
    @Autowired
    private LearnerSlotRepository slotRepo;
    @Autowired
    private QuizRepository quizRepo;
    @Autowired
    private QuizResultRepository quizResultRepo;
    @MockitoBean
    private PushNotifier pushNotifier;

    // ------------------------------------------------------------------ phụ huynh

    @Test
    void parentGetsOneRowPerReportRetryDoesNotDuplicateAndReadIsIdempotent() throws Exception {
        Account parent = adult("phu-huynh");
        LearnerGroup family = group(parent, LearningContext.FAMILY);
        LearnerSlot minh = slot(family, "Minh");

        notifications.notifyLearnerReportReady(minh);
        notifications.notifyLearnerReportReady(minh);   // gọi lại: không thêm dòng

        String listBody = mvc.perform(get("/api/notifications").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(1))
                .andExpect(jsonPath("$.result.items[0].type").value("REPORT_READY"))
                .andExpect(jsonPath("$.result.items[0].slotDisplayName").value("Minh"))
                .andExpect(jsonPath("$.result.items[0].title").value("Báo cáo của Minh đã sẵn sàng"))
                .andExpect(jsonPath("$.result.items[0].read").value(false))
                .andExpect(jsonPath("$.result.items[0].action.type").value("OPEN_LEARNER_REPORT"))
                .andExpect(jsonPath("$.result.unreadCount").value(1))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String id = com.jayway.jsonpath.JsonPath.read(listBody, "$.result.items[0].id");

        // Bé khác trong nhà là tin khác.
        notifications.notifyLearnerReportReady(slot(family, "Na"));
        assertThat(notificationRepo.findByRecipient_Id(parent.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);

        // Đọc một dòng: gọi lại vẫn 200 và readAt giữ nguyên bản đầu.
        String firstRead = mvc.perform(patch("/api/notifications/" + id + "/read").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.read").value(true))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String readAt = com.jayway.jsonpath.JsonPath.read(firstRead, "$.result.readAt");
        mvc.perform(patch("/api/notifications/" + id + "/read").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.readAt").value(readAt));

        mvc.perform(get("/api/notifications/unread-count").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.unreadCount").value(1));

        mvc.perform(patch("/api/notifications/read-all").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.updatedCount").value(1))
                .andExpect(jsonPath("$.result.unreadCount").value(0));

        // unreadOnly lọc đúng.
        mvc.perform(get("/api/notifications").param("unreadOnly", "true").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(0));
    }

    @Test
    void anotherAccountCannotReadOrMarkMyNotification() throws Exception {
        Account parent = adult("chu-so-huu");
        Account stranger = adult("nguoi-la");
        LearnerGroup family = group(parent, LearningContext.FAMILY);
        LearnerSlot kid = slot(family, "An");
        notifications.notifyLearnerReportReady(kid);
        UUID id = notificationRepo.findByRecipient_Id(parent.getId(),
                org.springframework.data.domain.PageRequest.of(0, 1)).getContent().get(0).getId();

        // Người lạ: danh sách rỗng, đọc hộ trả 404 1003 (không phải 403 — không lộ là có tồn tại).
        mvc.perform(get("/api/notifications").with(as(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(0));
        mvc.perform(patch("/api/notifications/" + id + "/read").with(as(stranger)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1003));
    }

    @Test
    void wipedSlotKeepsTheNotificationButHidesTheChildName() throws Exception {
        Account parent = adult("xoa-slot");
        LearnerGroup family = group(parent, LearningContext.FAMILY);
        LearnerSlot kid = slot(family, "Bi");
        notifications.notifyLearnerReportReady(kid);

        // Xoá slot = ẩn danh hoá thật: tên về NULL, thông báo cũ vẫn còn nhưng không lộ tên.
        kid.setDisplayName(null);
        kid.setStatus(SlotStatus.WIPED);
        kid.setWipedAt(START);
        slotRepo.save(kid);

        mvc.perform(get("/api/notifications").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(1))
                .andExpect(jsonPath("$.result.items[0].slotDisplayName").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].title").value(containsString("Học sinh đã xoá")));
    }

    // ------------------------------------------------------------------ push

    @Test
    void pushUsesTheBellTextAndCarriesNavigationData() {
        Account parent = adult("push-phu-huynh");
        LearnerGroup family = group(parent, LearningContext.FAMILY);
        LearnerSlot kid = slot(family, "Minh");
        org.mockito.Mockito.when(pushNotifier.isEnabled()).thenReturn(true);

        notifications.notifyLearnerReportReady(kid);

        ArgumentCaptor<PushMessage> sent = ArgumentCaptor.forClass(PushMessage.class);
        verify(pushNotifier).notify(eq(parent.getId()), sent.capture());
        PushMessage message = sent.getValue();
        assertThat(message.title()).contains("Minh");
        assertThat(message.body()).contains("Minh").contains("14 ngày");
        assertThat(message.data())
                .containsEntry("type", "REPORT_READY")
                .containsEntry("actionType", "OPEN_LEARNER_REPORT")
                .containsEntry("resourceId", kid.getId().toString())
                .containsKey("notificationId");
    }

    @Test
    void teacherPushFiresOnlyWhenTheGroupedRowIsCreatedNotOnEverySubmit() {
        Account teacher = adult("push-giao-vien");
        LearnerGroup room = group(teacher, LearningContext.CLASS);
        org.mockito.Mockito.when(pushNotifier.isEnabled()).thenReturn(true);

        notifications.notifyClassReportReady(room);
        // Nhận xét sau chỉ CẬP NHẬT dòng gộp: chuông nổi lại chưa đọc nhưng không đẩy thêm lần nữa.
        notifications.notifyClassReportReady(room);

        ArgumentCaptor<PushMessage> sent = ArgumentCaptor.forClass(PushMessage.class);
        verify(pushNotifier, times(1)).notify(eq(teacher.getId()), sent.capture());
        assertThat(sent.getValue().data())
                .containsEntry("actionType", "OPEN_GROUP_REPORT")
                .containsEntry("resourceId", room.getId().toString());
    }

    // ------------------------------------------------------------------ giáo viên

    @Test
    void teacherGetsOneGroupedRowPerQuizAndItReopensWhenAnotherStudentSubmits() throws Exception {
        Account teacher = adult("giao-vien");
        LearnerGroup room = group(teacher, LearningContext.CLASS);
        LearnerSlot first = slot(room, "An");
        LearnerSlot second = slot(room, "Binh");
        Quiz one = quiz(teacher, room, "Đề một", QuizKind.CLASS_TEST, null);
        Quiz two = quiz(teacher, room, "Đề hai", QuizKind.CLASS_TEST, null);
        quizResultRepo.save(result(two, first));
        notifications.notifyQuizSubmitted(first, two);
        quizResultRepo.save(result(one, first));
        notifications.notifyQuizSubmitted(first, one);   // dòng đề một mới hơn -> đang đứng đầu

        UUID rowTwo = notificationRepo.findByRecipient_Id(teacher.getId(),
                        org.springframework.data.domain.PageRequest.of(0, 10)).getContent().stream()
                .filter(n -> two.getId().equals(n.getQuizId())).findFirst().orElseThrow().getId();
        mvc.perform(patch("/api/notifications/" + rowTwo + "/read").with(as(teacher)))
                .andExpect(status().isOk());

        quizResultRepo.save(result(two, second));
        notifications.notifyQuizSubmitted(second, two);

        // Vẫn MỘT dòng cho đề hai, tiến độ cập nhật, dòng nổi lại chưa đọc VÀ nhảy lên đầu danh sách.
        mvc.perform(get("/api/notifications").with(as(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(2))
                .andExpect(jsonPath("$.result.items[0].id").value(rowTwo.toString()))
                .andExpect(jsonPath("$.result.items[0].slotId").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].title").value(containsString("2/2 em")))
                .andExpect(jsonPath("$.result.items[0].read").value(false))
                .andExpect(jsonPath("$.result.items[0].updatedAt").exists());
    }

    @Test
    void quizSubmittedAndReportReadyGoToTeacherAsGroupedRows() throws Exception {
        Account teacher = adult("gv-de");
        LearnerGroup room = group(teacher, LearningContext.CLASS);
        LearnerSlot kid = slot(room, "Cuong");

        Quiz quiz = quiz(teacher, room, "Kiểm tra chương 1", QuizKind.CLASS_TEST, null);
        quizResultRepo.save(result(quiz, kid));
        notifications.notifyQuizSubmitted(kid, quiz);

        // Báo cáo của từng em trong lớp KHÔNG bắn chuông giáo viên; chỉ khi có nhận xét cả lớp mới.
        notifications.notifyLearnerReportReady(kid);
        assertThat(notificationRepo.findByRecipient_Id(teacher.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).getContent())
                .noneMatch(n -> n.getType() == NotificationType.REPORT_READY);
        notifications.notifyClassReportReady(room);

        // Mốc thời gian cố định để thứ tự không phụ thuộc độ phân giải đồng hồ.
        var rows = notificationRepo.findByRecipient_Id(teacher.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).getContent();
        for (var n : rows) {
            Instant at = n.getType() == NotificationType.REPORT_READY
                    ? START.plusSeconds(2) : START.plusSeconds(1);
            n.setCreatedAt(at);
            n.setUpdatedAt(at);
        }
        notificationRepo.saveAll(rows);

        mvc.perform(get("/api/notifications").with(as(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(2))
                .andExpect(jsonPath("$.result.items[0].updatedAt").exists())
                .andExpect(jsonPath("$.result.items[0].type").value("REPORT_READY"))
                .andExpect(jsonPath("$.result.items[0].title").value(containsString("có nhận xét chung mới")))
                .andExpect(jsonPath("$.result.items[0].action.type").value("OPEN_GROUP_REPORT"))
                .andExpect(jsonPath("$.result.items[0].action.resourceId").value(room.getId().toString()))
                .andExpect(jsonPath("$.result.items[1].type").value("QUIZ_SUBMITTED"))
                .andExpect(jsonPath("$.result.items[1].title").value(containsString("Kiểm tra chương 1")))
                .andExpect(jsonPath("$.result.items[1].action.type").value("OPEN_QUIZ_RESULTS"));
    }

    // ------------------------------------------------------------------ phân trang

    @Test
    void invalidPagingIs1001() throws Exception {
        Account parent = adult("phan-trang");
        mvc.perform(get("/api/notifications").param("page", "-1").with(as(parent)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
        mvc.perform(get("/api/notifications").param("size", "0").with(as(parent)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
        mvc.perform(get("/api/notifications").param("size", "101").with(as(parent)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));
    }

    @Test
    void listIsNewestFirstAndPaged() throws Exception {
        Account parent = adult("sap-xep");
        LearnerGroup family = group(parent, LearningContext.FAMILY);
        for (String name : java.util.List.of("Be 1", "Be 2", "Be 3")) {
            notifications.notifyLearnerReportReady(slot(family, name));
        }
        // Mốc thời gian cố định: bé 3 mới nhất, bé 1 cũ nhất.
        var rows = notificationRepo.findByRecipient_Id(parent.getId(),
                org.springframework.data.domain.PageRequest.of(0, 10)).getContent();
        for (var n : rows) {
            Instant at = START.plusSeconds(n.getSlot().getDisplayName().charAt(3) - '0');
            n.setCreatedAt(at);
            n.setUpdatedAt(at);
        }
        notificationRepo.saveAll(rows);

        mvc.perform(get("/api/notifications").param("page", "0").param("size", "2").with(as(parent)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.items.length()").value(2))
                .andExpect(jsonPath("$.result.items[0].slotDisplayName").value("Be 3"))
                .andExpect(jsonPath("$.result.items[1].slotDisplayName").value("Be 2"))
                .andExpect(jsonPath("$.result.totalElements").value(3))
                .andExpect(jsonPath("$.result.totalPages").value(2))
                .andExpect(jsonPath("$.result.unreadCount").value(3));
    }

    // ------------------------------------------------------------------ dựng dữ liệu

    private Account adult(String tag) {
        Account account = new Account();
        account.setEmail(tag + "-" + System.nanoTime() + "@test.local");
        account.setDisplayName("Test " + tag);
        account.setCreatedAt(START);
        return accountRepo.save(account);
    }

    private LearnerGroup group(Account owner, LearningContext context) {
        LearnerGroup group = new LearnerGroup();
        group.setOwner(owner);
        group.setContext(context);
        group.setOpenContext(context);
        group.setName("Nhom " + System.nanoTime());
        group.setSlotLimit(context == LearningContext.CLASS ? 40 : 4);
        group.setConsentConfirmedAt(START);
        group.setOpenedAt(START);
        return groupRepo.save(group);
    }

    private LearnerSlot slot(LearnerGroup group, String name) {
        LearnerSlot slot = new LearnerSlot();
        slot.setGroup(group);
        slot.setCode(Long.toString(System.nanoTime(), 36).toUpperCase());
        slot.setPinHash("x");
        slot.setDisplayName(name);
        slot.setStatus(SlotStatus.ACTIVE);
        slot.setCreatedAt(START);
        return slotRepo.save(slot);
    }

    private Quiz quiz(Account owner, LearnerGroup group, String title, QuizKind kind, Integer chapter) {
        Quiz quiz = new Quiz();
        quiz.setOwner(owner);
        quiz.setGroup(group);
        quiz.setTitle(title);
        quiz.setKind(kind);
        quiz.setChapter(chapter);
        quiz.setPublishedAt(START);
        return quizRepo.save(quiz);
    }

    private QuizResult result(Quiz quiz, LearnerSlot slot) {
        QuizResult result = new QuizResult();
        result.setQuiz(quiz);
        result.setSlot(slot);
        result.setSubmittedAt(START);
        result.setScore(1);
        return result;
    }

    private static RequestPostProcessor as(Account account) {
        String id = account.getId().toString();
        return jwt().jwt(j -> j.subject(id)).authorities(new SimpleGrantedAuthority("TYP_ACCOUNT"));
    }
}
