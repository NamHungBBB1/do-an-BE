package com.doan.game;

import com.doan.game.configuration.ClockConfig;
import com.doan.game.security.FirebaseIdTokenDecoder;
import com.doan.game.entity.Account;
import com.doan.game.entity.Entitlement;
import com.doan.game.entity.LearnerGroup;
import com.doan.game.entity.LearnerSlot;
import com.doan.game.enums.EntitlementSource;
import com.doan.game.enums.LearningContext;
import com.doan.game.enums.PlanKind;
import com.doan.game.enums.SlotStatus;
import com.doan.game.enums.TokenPurpose;
import com.doan.game.exception.AppException;
import com.doan.game.exception.ErrorCode;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.EntitlementRepository;
import com.doan.game.repository.LearnerGroupRepository;
import com.doan.game.repository.LearnerSlotRepository;
import com.doan.game.repository.VerificationTokenRepository;
import com.doan.game.service.OutgoingMail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Luồng auth đi qua HTTP thật (MockMvc + H2). Điểm khác mọi test trước: lần đầu có token THẬT
 * để dùng — AdminPlanFlowTest phải giả JWT bằng spring-security-test vì chưa có chỗ nào phát.
 * Ca thứ hai kiểm đúng điều đó: token lấy từ /login đem sang endpoint khác, không còn 3003.
 *
 * Mail không gửi thật (máy không có MAIL_HOST nên MailService chỉ in log). Token gốc được bắt ở
 * đây bằng một listener THẬT chứ không mock MailService — thay bean bằng mock sẽ làm mất luôn
 * việc đăng ký @TransactionalEventListener, nên không bắt được sự kiện nào.
 *
 * Đồng hồ đóng băng ở 10:00 sáng 02/10/2026 giờ Việt Nam, nên hạn token và khoá 15 phút kiểm
 * được ngay thay vì phải chờ.
 */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.hbm2ddl.halt_on_error=true",
        // Cố ý chọn email mà có email khác là CHUỖI CON của nó: min@fifteen.com nằm trong
        // admin@fifteen.com. Ca 10 dùng đúng cái bẫy này.
        "app.admin-emails=admin@fifteen.com,gg-admin@gmail.com",
        // Ca 31, 32 đếm tới lượt thứ 6; production mặc định 30 (24/10, phòng chung NAT).
        "app.ratelimit.mail-per-window=5"})
@AutoConfigureMockMvc
class AuthFlowTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-10-02T03:00:00Z"), ClockConfig.VN);
    private static final Pattern OTP_IN_MAIL = Pattern.compile(">(\\d{6})</p>");

    @Autowired MockMvc mvc;
    @Autowired AccountRepository accountRepo;
    @Autowired EntitlementRepository entitlementRepo;
    @Autowired LearnerGroupRepository groupRepo;
    @Autowired LearnerSlotRepository slotRepo;
    @Autowired PasswordEncoder encoder;
    @Autowired VerificationTokenRepository tokenRepo;
    @Autowired MailCatcher mailCatcher;
    @Autowired FakeGoogleDecoder price;
    @Autowired MutableClock clock;

    @BeforeEach
    void resetMailbox() {
        mailCatcher.sent.clear();
        price.user = null;
        clock.now = FIXED_CLOCK.instant();
    }

    // ------------------------------------------------------------------ 1
    @Test
    void cannotLoginBeforeEmailVerified() throws Exception {
        String email = "khaxacminh-" + System.nanoTime() + "@test.local";
        register(email);

        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(3011));
    }

    // ------------------------------------------------------------------ 2
    @Test
    void verifiedUserLogsInAndTokenWorksElsewhere() throws Exception {
        String email = "hanhtinh-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        var res = mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.result.refreshToken").doesNotExist())
                .andExpect(jsonPath("$.result.expiresIn").value(168 * 3600))
                .andReturn();

        String jwt = extractJwt(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
        // 4005 = giao dịch không có trong bảng. Quan trọng là KHÔNG phải 3003: token thật đã qua
        // được chặn cửa, và subject của nó đọc ra đúng id tài khoản.
        mvc.perform(get("/api/payments/123").header("Authorization", "Bearer " + jwt))
                .andExpect(jsonPath("$.code").value(4005));
    }

    // ------------------------------------------------------------------ 3
    @Test
    void duplicateEmailWithDifferentCaseIsRejected() throws Exception {
        String email = "trung-" + System.nanoTime() + "@test.local";
        register(email);
        // Chỉ tài khoản ĐÃ xác minh mới "đã có chủ" — chưa xác minh thì đăng ký lại được (ca 27).
        verify(tokenFromMail());

        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson(email.toUpperCase(Locale.ROOT))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(3001));
    }

    // ------------------------------------------------------------------ 4
    @Test
    void fiveWrongPasswordsLockTheAccount() throws Exception {
        String email = "sailan-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());
        mailCatcher.sent.clear();

        for (int i = 1; i <= 5; i++) {
            mvc.perform(login(email, "saisaitinh-" + i))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(3002));
        }
        // Mật khẩu ĐÚNG ở lần 6 vẫn bị chặn. Đây là ca canh bẫy transaction: nếu login có
        // @Transactional thì 5 lần sai vừa rồi bị rollback, bộ đếm về 0 và lần này lọt.
        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(3016));

        // Đăng nhập không bao giờ gửi mail — kể cả lần bị khoá.
        assertThat(mailCatcher.sent).isEmpty();
    }

    // ------------------------------------------------------------------ 5
    /**
     * Mã đã dùng không dùng lại được, và câu trả lời phải GIỐNG email lạ (3012): ném 3014 "đã xác minh"
     * trước khi kiểm mã là oracle dò email không tốn mail (rà soát 09/10, S-03).
     */
    @Test
    void verifyingTwiceLooksLikeWrongCode() throws Exception {
        String email = "haiLan-" + System.nanoTime() + "@test.local";
        register(email);
        String otp = tokenFromMail();

        verify(otp);
        mvc.perform(verifyOtp(email, otp))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(3012));
    }

    // ------------------------------------------------------------------ 6
    @Test
    void forgotPasswordForUnknownEmailReturns200WithoutMail() throws Exception {
        mvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"khongco-that-" + System.nanoTime() + "@test.local\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        assertThat(mailCatcher.sent).isEmpty();
    }

    // ------------------------------------------------------------------ 7
    @Test
    void resetPasswordInvalidatesOldPassword() throws Exception {
        String email = "datlai-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        mvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"" + tokenFromMail()
                                + "\",\"newPassword\":\"matkhaumoi123\"}"))
                .andExpect(status().isOk());

        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));
        mvc.perform(login(email, "matkhaumoi123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());
    }

    // ------------------------------------------------------------------ 7b
    /**
     * Tài khoản tạo bằng Google chưa có mật khẩu: OTP gửi về chính email là bằng chứng sở hữu hộp
     * thư, nên "Quên mật khẩu" phải TẠO được dòng PASSWORD thay vì trả 3002. Credential GOOGLE vẫn
     * giữ nguyên — sau đó vào được bằng cả hai đường.
     */
    @Test
    void resetPasswordCreatesPasswordForGoogleOnlyAccount() throws Exception {
        String email = "gg-datmk-" + System.nanoTime() + "@gmail.com";
        price.user = new FirebaseIdTokenDecoder.FirebaseUser(
                "uid-datmk-" + System.nanoTime(), email, "Nguyen Google", true);
        mvc.perform(loginWithGoogle("GOOGLE", "token-that")).andExpect(status().isOk());

        mvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());
        // Chưa có mật khẩu thì mail phải nói "tạo", không phải "đặt lại".
        assertThat(lastMail().subject()).isEqualTo("Mã tạo mật khẩu FinTeen");

        mvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"" + tokenFromMail()
                                + "\",\"newPassword\":\"matkhaumoi123\"}"))
                .andExpect(status().isOk());

        // Đường mật khẩu vừa tạo dùng được...
        mvc.perform(login(email, "matkhaumoi123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());
        // ...và Google vẫn vào đúng tài khoản đó (không tạo tài khoản mới).
        mvc.perform(loginWithGoogle("GOOGLE", "token-that")).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 7c
    @Test
    void resetPasswordRejectsPasswordOver72BytesWithoutConsumingOtp() throws Exception {
        String email = "datlai-72b-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        mvc.perform(post("/api/auth/password/forgot")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());
        String otp = tokenFromMail();

        // 73 ASCII bytes (> 72-byte BCrypt ceiling) -> 400 / 1001, not 500.
        mvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"" + otp
                                + "\",\"newPassword\":\"" + "a".repeat(73) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));

        // 25 Vietnamese 3-byte chars = 75 UTF-8 bytes -> 400 / 1001.
        mvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"" + otp
                                + "\",\"newPassword\":\"" + "ệ".repeat(25) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));

        // Exact 72-byte boundary succeeds with the same unconsumed OTP.
        String maxValidPassword = "b".repeat(72);
        mvc.perform(post("/api/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"" + otp
                                + "\",\"newPassword\":\"" + maxValidPassword + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(login(email, maxValidPassword))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());
    }

    // ------------------------------------------------------------------ 8
    @Test
    void activeParentPlanGivesParentScope() throws Exception {
        String email = "cogoi-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        Account a = accountRepo.findByEmailIgnoreCase(email).orElseThrow();
        Entitlement e = new Entitlement();
        e.setAccount(a);
        e.setKind(PlanKind.PARENT);
        e.setStartsOn(LocalDate.now(FIXED_CLOCK).minusDays(1));
        e.setExpiresOn(LocalDate.now(FIXED_CLOCK).plusMonths(3));
        e.setSource(EntitlementSource.ADMIN);
        e.setGrantedBy(a);
        e.setCreatedAt(Instant.now(FIXED_CLOCK));
        entitlementRepo.save(e);

        var res = mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn();
        String jwt = extractJwt(res.getResponse().getContentAsString(StandardCharsets.UTF_8));

        // /api/slots/** chặn bằng SCOPE_PARENT | SCOPE_TEACHER. Không 403 tức là token đã mang scope.
        var response = mvc.perform(post("/api/slots")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Be\",\"context\":\"FAMILY\"}"))
                .andReturn();
        assertThat(response.getResponse().getStatus()).isNotEqualTo(403);
        assertThat(response.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\":3004");
    }

    // ------------------------------------------------------------------ 9
    @Test
    void childLogsInWithCodeAndPinAndFiveWrongPinsLockTheSlot() throws Exception {
        String code = "MA" + (System.nanoTime() % 100000);
        slot(code, "123456", SlotStatus.ACTIVE);

        mvc.perform(loginSlot(code, "123456"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.result.expiresIn").value(8 * 3600));

        for (int i = 1; i <= 5; i++) {
            mvc.perform(loginSlot(code, "99999" + i))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(3002));
        }
        // PIN đúng vẫn vào không được. Khoá 15 phút tính từ lockedUntil, không có job mở khoá.
        mvc.perform(loginSlot(code, "123456"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(3008));
    }

    // ------------------------------------------------------------------ 9b
    /** S3 LOCKED → UNLOCKED after 15 minutes: still 3008 at +14 min 59 s, the right PIN works again at +15 min. */
    @Test
    void lockedSlotUnlocksAfterFifteenMinutes() throws Exception {
        String code = "MB" + (System.nanoTime() % 100000);
        slot(code, "123456", SlotStatus.ACTIVE);
        for (int i = 1; i <= 5; i++) {
            mvc.perform(loginSlot(code, "99999" + i)).andExpect(jsonPath("$.code").value(3002));
        }
        Instant lockedAt = clock.now;

        clock.now = lockedAt.plusSeconds(15 * 60 - 1);
        mvc.perform(loginSlot(code, "123456"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(3008));

        clock.now = lockedAt.plusSeconds(15 * 60);
        mvc.perform(loginSlot(code, "123456"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());
        // A successful login resets the counter: one wrong PIN later does not lock again.
        mvc.perform(loginSlot(code, "999990")).andExpect(jsonPath("$.code").value(3002));
        mvc.perform(loginSlot(code, "123456")).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 10
    /**
     * ADMIN_EMAILS khớp TỪNG EMAIL, không phải {@code String.contains}.
     *
     * Với ADMIN_EMAILS=admin@fifteen.com, chuỗi "min@fifteen.com" là chuỗi con. Nếu dùng contains
     * thì chỉ cần tự đăng ký min@fifteen.com là lên được quyền admin — không cần biết mật khẩu ai.
     * Email cố ý viết cứng, không có nanoTime: cần chính xác từng ký tự để bẫy mới trúng.
     */
    @Test
    void substringOfAdminEmailDoesNotGetAdmin() throws Exception {
        String substringEmail = "min@fifteen.com";
        register(substringEmail);
        verify(tokenFromMail());

        var res = mvc.perform(login(substringEmail, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(extractScope(extractJwt(res.getResponse().getContentAsString(StandardCharsets.UTF_8))))
                .doesNotContain("ADMIN");

        // Đối chứng: chính email trong danh sách thì vẫn phải được cấp, không phải hỏng vì tôi sửa lỗi.
        register("admin@fifteen.com");
        verify(tokenFromMail());

        var res2 = mvc.perform(login("admin@fifteen.com", "matkhau123"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(extractScope(extractJwt(res2.getResponse().getContentAsString(StandardCharsets.UTF_8))))
                .contains("ADMIN");
    }

    // ------------------------------------------------------------------ 11
    /**
     * Mã 6 số chỉ có 1 triệu tổ hợp: sai 5 lần thì mã chết, kể cả lần thứ 6 gõ ĐÚNG. Bộ đếm phải
     * sống qua lỗi — verifyEmail cố ý không @Transactional, nếu lỡ thêm vào thì ca này đỏ.
     */
    @Test
    void fiveWrongOtpsKillTheCode() throws Exception {
        String email = "doma-" + System.nanoTime() + "@test.local";
        register(email);
        String otp = tokenFromMail();
        String wrong = otp.equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 5; i++) {
            mvc.perform(verifyOtp(email, wrong))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(3012));
        }
        mvc.perform(verifyOtp(email, otp))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(3012));
    }

    /** Gửi lại mã thì mã cũ chết: lúc nào cũng chỉ một mã sống, gửi lại không nhân đôi số lần đoán. */
    @Test
    void resendKillsOldCodeAndNewCodeWorks() throws Exception {
        String email = "guilai-" + System.nanoTime() + "@test.local";
        register(email);
        String oldOtp = tokenFromMail();

        // Đồng hồ đóng băng nên chặn "gửi lại trong 1 phút" luôn bật — lùi createdAt của mã cũ.
        UUID accountId = accountRepo.findByEmailIgnoreCase(email).orElseThrow().getId();
        tokenRepo.findByAccount_IdAndPurposeAndUsedAtIsNull(accountId, TokenPurpose.VERIFY_EMAIL)
                .forEach(t -> { t.setCreatedAt(t.getCreatedAt().minusSeconds(120)); tokenRepo.save(t); });
        mvc.perform(post("/api/auth/verify/resend").param("email", email)).andExpect(status().isOk());
        String newOtp = tokenFromMail();

        if (!oldOtp.equals(newOtp)) {
            mvc.perform(verifyOtp(email, oldOtp))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(3012));
        }
        verify(newOtp);
    }

    /** Email không có tài khoản trả cùng lỗi với mã sai — không dò được email nào đã đăng ký. */
    @Test
    void unknownEmailOtpLooksLikeWrongCode() throws Exception {
        mvc.perform(verifyOtp("khongco-" + System.nanoTime() + "@test.local", "123456"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(3012));
    }

    // ------------------------------------------------------------------ 12  (C1)
    /** FE cần "tôi là ai" sau khi đăng nhập: email, tên, gói và vai lấy từ database. */
    @Test
    void meReturnsEmailPlansAndRoles() throws Exception {
        String email = "toilaai-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        String jwt = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.email").value(email))
                .andExpect(jsonPath("$.result.displayName").value("Nguyen Test"))
                .andExpect(jsonPath("$.result.plans").isArray())
                .andExpect(jsonPath("$.result.roles").isArray());
    }

    // ------------------------------------------------------------------ 12b  (hồ sơ)
    /**
     * Sửa hồ sơ: đổi tên hiển thị rồi đọc lại phải thấy tên mới; tên rỗng bị từ chối; tên quá
     * dài bị từ chối; và client không có đường nào tự đổi email dù có gửi kèm trong body.
     */
    @Test
    void updateMeChangesDisplayNameOnly() throws Exception {
        String email = "suahoso-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        String jwt = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        mvc.perform(patch("/api/auth/me")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"  Phu Huynh Moi  \",\"email\":\"hacker@test.local\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.displayName").value("Phu Huynh Moi"))
                .andExpect(jsonPath("$.result.email").value(email));

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.displayName").value("Phu Huynh Moi"))
                .andExpect(jsonPath("$.result.email").value(email));

        // Đổi tên không được đá người dùng ra ngoài: token cũ vẫn dùng được.
        mvc.perform(patch("/api/auth/me")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));

        mvc.perform(patch("/api/auth/me")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"" + "a".repeat(81) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001));

        // Không có token thì không sửa được hồ sơ ai cả.
        mvc.perform(patch("/api/auth/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Ke Gian\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ 13  (C2 + C3)
    /**
     * Đổi mật khẩu phải đưa mật khẩu cũ, và làm token CŨ chết ngay — nếu không thì kẻ đang
     * giữ token bị đánh cắp vẫn đi lại được cả tuần dù chủ đã đổi mật khẩu.
     */
    @Test
    void changePasswordIssuesNewTokenAndRevokesOld() throws Exception {
        String email = "doimk-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        String old = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        // Không có mật khẩu cũ thì token đánh cắp cũng đổi được mật khẩu -> bị từ chối.
        mvc.perform(post("/api/auth/password/change")
                        .header("Authorization", "Bearer " + old)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"sai-het\",\"newPassword\":\"matkhaumoi123\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));

        // Mật khẩu cũ đúng -> 200 và trả token MỚI, vì token cũ vừa bị chính cú này thu hồi.
        var res = mvc.perform(post("/api/auth/password/change")
                        .header("Authorization", "Bearer " + old)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"matkhau123\",\"newPassword\":\"matkhaumoi123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty())
                .andReturn();
        String newToken = extractJwt(res.getResponse().getContentAsString(StandardCharsets.UTF_8));

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + old))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + newToken))
                .andExpect(status().isOk());

        // Vào được bằng mật khẩu mới, còn mật khẩu cũ thì không.
        mvc.perform(login(email, "matkhau123")).andExpect(status().isUnauthorized());
        mvc.perform(login(email, "matkhaumoi123")).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 14  (C4)
    /**
     * Token trẻ (typ=SLOT, sub là id slot) không được gọi API người lớn: controller đọc
     * jwt.getSubject() như id tài khoản thì sẽ tra ra slotId và không ra tài khoản nào.
     */
    @Test
    void childTokenCannotCallAdultApi() throws Exception {
        String code = "MA" + (System.nanoTime() % 100000);
        slot(code, "123456", SlotStatus.ACTIVE);

        String childToken = extractJwt(mvc.perform(loginSlot(code, "123456"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(extractScope(childToken)).isEqualTo("CHILD");

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + childToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(3004));
        mvc.perform(get("/api/payments/1").header("Authorization", "Bearer " + childToken))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ 15
    /**
     * Token sai / hết hạn phải ra CÙNG vỏ ApiResponse như mọi lỗi khác. Nếu không ghi
     * authenticationEntryPoint riêng thì Spring trả 401 với thân rỗng, FE không có code để bắt.
     */
    @Test
    void invalidTokenStillReturnsApiResponse() throws Exception {
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer khong-phai-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3003));
    }

    // ------------------------------------------------------------------ 16 (Google)
    /**
     * Nút Google cho người CHƯA có tài khoản: BE kiểm ID token rồi tạo Account + Credential
     * GOOGLE và phát JWT như đăng nhập mật khẩu. Bean kiểm token được thay bằng stub nên test
     * không gọi Google thật — chữ ký thật do FirebaseIdTokenDecoderTest kiểm riêng.
     */
    @Test
    void googleLoginCreatesAccountThenReusesIt() throws Exception {
        String email = "gg-" + System.nanoTime() + "@gmail.com";
        price.user = new FirebaseIdTokenDecoder.FirebaseUser(
                "uid-" + System.nanoTime(), email, "Nguyen Test", true);

        String jwt = extractJwt(mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.email").value(email));

        // Đăng nhập lần hai bằng CÙNG uid: vào đúng tài khoản cũ, không sinh bản sao.
        long before = accountRepo.count();
        mvc.perform(loginWithGoogle("GOOGLE", "token-that")).andExpect(status().isOk());
        assertThat(accountRepo.count()).isEqualTo(before);
    }

    // ------------------------------------------------------------------ 17 (Google)
    /** Email đã có tài khoản mật khẩu → 3020, KHÔNG gộp (gộp là nuốt mất mật khẩu người ta). */
    @Test
    void googleLoginWithPasswordAccountEmailReturns3020() throws Exception {
        String email = "co-mk-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());

        price.user = new FirebaseIdTokenDecoder.FirebaseUser(
                "uid-" + System.nanoTime(), email, "Nguyen Test", true);
        mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(3020));
    }

    // ------------------------------------------------------------------ 18 (Google)
    /** Token không kiểm được và email Google chưa xác minh: cả hai 3002, không lộ khác biệt. */
    @Test
    void googleLoginWithBadTokenOrUnverifiedEmailReturns3002() throws Exception {
        mvc.perform(loginWithGoogle("GOOGLE", "token-sai"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));

        price.user = new FirebaseIdTokenDecoder.FirebaseUser(
                "uid-" + System.nanoTime(), "chua-xac-minh@gmail.com", "Ten", false);
        mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));
    }

    // ------------------------------------------------------------------ 19 (Google)
    /**
     * Liên kết: người đang đăng nhập bằng mật khẩu gắn Google vào tài khoản của mình, rồi đăng
     * nhập bằng Google ra CÙNG tài khoản. Khóa là uid Firebase nên email Google khác vẫn vào đúng.
     */
    @Test
    void linkGoogleThenGoogleLoginReachesSameAccount() throws Exception {
        String email = "gop-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());
        String uid = "uid-gop-" + System.nanoTime();
        price.user = new FirebaseIdTokenDecoder.FirebaseUser(uid, email, "Nguyen Test", true);

        String passwordJwt = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        mvc.perform(post("/api/auth/link/google")
                        .header("Authorization", "Bearer " + passwordJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(googleLoginJson("GOOGLE", "token-that")))
                .andExpect(status().isOk());

        // Gắn lại lần nữa: lặp vô hại, không tạo Credential thứ hai.
        mvc.perform(post("/api/auth/link/google")
                        .header("Authorization", "Bearer " + passwordJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(googleLoginJson("GOOGLE", "token-that")))
                .andExpect(status().isOk());

        // Cùng uid, email KHÁC: vẫn vào tài khoản cũ vì khóa là uid chứ không phải email.
        price.user = new FirebaseIdTokenDecoder.FirebaseUser(uid, "google-khac@gmail.com", "Ten khac", true);
        String googleJwt = extractJwt(mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + googleJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.email").value(email));
    }

    // ------------------------------------------------------------------ 20 (L-18)
    /**
     * Bấm nút Google hai lần ở lần ĐẦU (gặp thật 04/10 với token Google thật): nhiều request cùng
     * tạo một tài khoản. Tất cả phải 200 và ra CÙNG một tài khoản — trước khi sửa, request sau ra
     * 500 (khoá bảng H2 hết giờ) hoặc 3020 (UNIQUE trên PostgreSQL).
     */
    @Test
    void concurrentFirstGoogleLoginsYieldOneAccount() throws Exception {
        String email = "gg-dup-" + System.nanoTime() + "@gmail.com";
        price.user = new FirebaseIdTokenDecoder.FirebaseUser("uid-dup-" + System.nanoTime(), email, "Bam Dup", true);
        long before = accountRepo.count();

        int threads = 4;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch startSignal = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<String>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                startSignal.await();
                var r = mvc.perform(loginWithGoogle("GOOGLE", "token-that")).andReturn().getResponse();
                return r.getStatus() + " " + r.getContentAsString(StandardCharsets.UTF_8);
            }));
        }
        startSignal.countDown();
        java.util.Set<String> currentAccountId = new java.util.HashSet<>();
        for (var f : futures) {
            String r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(r).as("moi request phai 200: " + r).startsWith("200 ");
            String jwt = extractJwt(r);
            currentAccountId.add(new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8)
                    .replaceAll(".*\"sub\":\"([^\"]+)\".*", "$1"));
        }
        pool.shutdown();
        assertThat(currentAccountId).as("cung mot tai khoan").hasSize(1);
        assertThat(accountRepo.count()).isEqualTo(before + 1);
    }

    // ------------------------------------------------------------------ 21 (L-16)
    /** Người trong ADMIN_EMAILS đăng ký bằng Google cũng được ADMIN (email đã do Google xác minh). */
    @Test
    void adminEmailSigningUpWithGoogleGetsAdmin() throws Exception {
        price.user = new FirebaseIdTokenDecoder.FirebaseUser("uid-adm-" + System.nanoTime(),
                "gg-admin@gmail.com", "Admin Google", true);
        String jwt = extractJwt(mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(extractScope(jwt)).isEqualTo("ADMIN");
    }

    // ------------------------------------------------------------------ 22 (L-13)
    /**
     * Mua gói SAU khi đã đăng nhập: token cũ (scope rỗng) không bị đá ra 401 mà có quyền PARENT
     * ngay ở request kế tiếp — decoder thay scope bằng vai + gói hiện có trong DB.
     */
    @Test
    void buyingPlanAfterLoginUpdatesScopeWithoutLogout() throws Exception {
        String email = "muasau-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());
        String jwt = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(extractScope(jwt)).isEmpty();

        mvc.perform(post("/api/slots").header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        Account a = accountRepo.findByEmailIgnoreCase(email).orElseThrow();
        Entitlement e = new Entitlement();
        e.setAccount(a);
        e.setKind(PlanKind.PARENT);
        e.setStartsOn(LocalDate.now(FIXED_CLOCK));
        e.setExpiresOn(LocalDate.now(FIXED_CLOCK).plusMonths(3).minusDays(1));
        e.setSource(EntitlementSource.ADMIN);
        e.setGrantedBy(a);
        e.setCreatedAt(Instant.now(FIXED_CLOCK));
        entitlementRepo.save(e);

        // Cùng token cũ: vẫn đăng nhập (không 401), và giờ qua được cửa PARENT (không 403).
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.plans[0]").value("PARENT"));
        var response = mvc.perform(post("/api/slots").header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn();
        assertThat(response.getResponse().getStatus()).isNotIn(401, 403);
    }

    // ------------------------------------------------------------------ 23 (token thật)
    /**
     * Token THẬT lấy từ /api/auth/verify (đăng ký → OTP → token) rồi gọi GET /api/entitlements.
     * Khác với EntitlementFlowTest (jwt giả): ca này đi qua RevocationAwareJwtDecoder thật, nên
     * cửa TYP_ACCOUNT và cách decoder đọc subject được kiểm trên đúng token BE tự cấp.
     */
    @Test
    void realTokenListsOwnEntitlements() throws Exception {
        String email = "goicu-" + System.nanoTime() + "@test.local";
        register(email);
        String jwt = extractJwt(mvc.perform(verifyOtp(email, tokenFromMail()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        Account a = accountRepo.findByEmailIgnoreCase(email).orElseThrow();
        Entitlement e = new Entitlement();
        e.setAccount(a);
        e.setKind(PlanKind.PARENT);
        e.setStartsOn(LocalDate.now(FIXED_CLOCK).minusDays(1));
        e.setExpiresOn(LocalDate.now(FIXED_CLOCK).plusMonths(3));
        e.setSource(EntitlementSource.ADMIN);
        e.setGrantedBy(a);
        e.setCreatedAt(Instant.now(FIXED_CLOCK));
        entitlementRepo.save(e);

        mvc.perform(get("/api/entitlements").header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].kind").value("PARENT"));
    }

    // ------------------------------------------------------------------ dựng dữ liệu
    // ------------------------------------------------------------------ 27 (rà soát 09/10, S-01)
    /**
     * Email có dòng nhưng chưa ai nhập OTP thì chưa có chủ: đăng ký lại GHI ĐÈ mật khẩu, không 3001.
     * Trước đây kẻ đăng ký trước giữ mật khẩu, chủ hộp thư xác minh qua "gửi lại mã" là hai người cùng vào.
     */
    @Test
    void registeringAgainOnUnverifiedEmailReplacesPassword() throws Exception {
        String email = "chiem-truoc-" + System.nanoTime() + "@test.local";
        register(email); // kẻ xấu đăng ký trước: matkhau123, không có mã

        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"chuthat456\","
                                + "\"displayName\":\"Chu That\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        // Đăng ký lại trong 1 phút không gửi thêm mail (24/10): không thì đăng ký lặp là dội mail vào hộp thư người khác.
        assertThat(mailCatcher.sent.stream().filter(m -> m.to().equals(email)).count()).isEqualTo(1);

        verify(tokenFromMail()); // chủ hộp thư nhập mã đang sống (mã của lá mail duy nhất)
        mvc.perform(login(email, "chuthat456")).andExpect(status().isOk());
        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));
    }

    // ------------------------------------------------------------------ 28 (S-01, Google)
    /** Google (hộp thư đã xác nhận) chiếm dòng chưa xác minh do người lạ đăng ký: mật khẩu cũ bị gỡ. */
    @Test
    void googleLoginTakesOverUnverifiedPasswordAccount() throws Exception {
        String email = "gg-chiem-" + System.nanoTime() + "@test.local";
        register(email);

        price.user = new FirebaseIdTokenDecoder.FirebaseUser(
                "uid-" + System.nanoTime(), email, "Nguyen Google", true);
        mvc.perform(loginWithGoogle("GOOGLE", "token-that"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());

        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(3002));
        assertThat(accountRepo.findByEmailIgnoreCase(email).orElseThrow().getEmailVerifiedAt()).isNotNull();
    }

    // ------------------------------------------------------------------ 29 (S-05)
    /** Đổi mật khẩu sai mật khẩu cũ cũng đếm và khoá 15 phút như /login — token đánh cắp không dò được. */
    @Test
    void changePasswordWrongOldPasswordLocksAccountAfterFiveTries() throws Exception {
        String email = "doi-mk-khoa-" + System.nanoTime() + "@test.local";
        register(email);
        verify(tokenFromMail());
        String jwt = extractJwt(mvc.perform(login(email, "matkhau123"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/password/change")
                            .header("Authorization", "Bearer " + jwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"oldPassword\":\"sai-" + i + "\",\"newPassword\":\"matkhaumoi123\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(3002));
        }
        // Lần 6 đã khoá — kể cả mật khẩu cũ đúng; /login cũng khoá.
        mvc.perform(post("/api/auth/password/change")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"matkhau123\",\"newPassword\":\"matkhaumoi123\"}"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(3016));
        mvc.perform(login(email, "matkhau123"))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(3016));
    }

    // ------------------------------------------------------------------ 30 (S-04)
    /** Lượt đoán OTP trừ nguyên tử trong DB: đúng 5 lượt rồi 0, không phụ thuộc đọc-ghi của từng request. */
    @Test
    void otpAttemptsAreConsumedAtomically() throws Exception {
        String email = "otp-nguyen-tu-" + System.nanoTime() + "@test.local";
        register(email);
        UUID accountId = accountRepo.findByEmailIgnoreCase(email).orElseThrow().getId();
        UUID tokenId = tokenRepo
                .findTopByAccount_IdAndPurposeOrderByCreatedAtDesc(accountId, TokenPurpose.VERIFY_EMAIL)
                .orElseThrow().getId();

        for (int i = 0; i < 5; i++) {
            assertThat(tokenRepo.consumeAttempt(tokenId, 5)).isEqualTo(1);
        }
        assertThat(tokenRepo.consumeAttempt(tokenId, 5)).isZero();
        // Mã còn sống nhưng hết lượt: gõ đúng cũng 3012.
        mvc.perform(verifyOtp(email, tokenFromMail()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(3012));
    }

    // ------------------------------------------------------------------ 31 (S-02)
    /** Một IP ngoài (qua nginx, X-Forwarded-For) gọi cửa gửi mail quá 5 lần trong cửa sổ → 429 / 1005. */
    @Test
    void sixthMailRequestFromSameIpIsRateLimited() throws Exception {
        String ip = "203.0.113." + (System.nanoTime() % 200 + 1);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/register")
                            .header("X-Forwarded-For", "10.0.0.1, " + ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(registerJson("spam-" + System.nanoTime() + "-" + i + "@test.local")))
                    .andExpect(status().isOk());
        }
        mvc.perform(post("/api/auth/register")
                        .header("X-Forwarded-For", "10.0.0.1, " + ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("spam-cuoi-" + System.nanoTime() + "@test.local")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1005));
        // Gọi nội bộ (không header, loopback) không bị ảnh hưởng.
        register("khac-ip-" + System.nanoTime() + "@test.local");
    }

    /** 25/11: đường mã hoá phần trăm (%66orgot = forgot) vẫn tới controller → phải bị đếm như đường thường. */
    @Test
    void percentEncodedMailPathIsRateLimitedToo() throws Exception {
        String ip = "198.18.0." + (System.nanoTime() % 200 + 1);
        java.net.URI encoded = java.net.URI.create("/api/auth/password/%66orgot");
        for (int i = 0; i < 5; i++) {
            mvc.perform(post(encoded)
                            .header("X-Forwarded-For", "10.0.0.2, " + ip)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"enc-" + System.nanoTime() + "-" + i + "@test.local\"}"))
                    .andExpect(status().isOk());
        }
        mvc.perform(post(encoded)
                        .header("X-Forwarded-For", "10.0.0.2, " + ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"enc-cuoi-" + System.nanoTime() + "@test.local\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1005));
    }

    /**
     * Sự cố 24/10: qua đường hầm cloudflared, phần tử cuối X-Forwarded-For luôn là 127.0.0.1 → phải tách người dùng theo
     * CF-Connecting-IP, không thì cả hệ thống chung một bộ đếm. 429 phải có header CORS để FE đọc được câu báo.
     */
    @Test
    void tunnelUsersAreCountedByCloudflareIpAnd429CarriesCors() throws Exception {
        String a = "198.51.100." + (System.nanoTime() % 200 + 1);
        String b = "192.0.2." + (System.nanoTime() % 200 + 1);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/register")
                            .header("X-Forwarded-For", a + ", 127.0.0.1")
                            .header("CF-Connecting-IP", a)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(registerJson("tunnel-a-" + System.nanoTime() + "-" + i + "@test.local")))
                    .andExpect(status().isOk());
        }
        mvc.perform(post("/api/auth/register")
                        .header("X-Forwarded-For", a + ", 127.0.0.1")
                        .header("CF-Connecting-IP", a)
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("tunnel-a-cuoi-" + System.nanoTime() + "@test.local")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(1005))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        // Người khác cũng qua đường hầm (cùng 127.0.0.1) vẫn đăng ký được.
        mvc.perform(post("/api/auth/register")
                        .header("X-Forwarded-For", b + ", 127.0.0.1")
                        .header("CF-Connecting-IP", b)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson("tunnel-b-" + System.nanoTime() + "@test.local")))
                .andExpect(status().isOk());
    }

    private void register(String email) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerJson(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    /** Xác minh bằng mã OTP của lá mail mới nhất, gửi tới đúng email người nhận lá đó. */
    private void verify(String otp) throws Exception {
        mvc.perform(verifyOtp(lastMail().to(), otp))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.accessToken").isNotEmpty());
    }

    private static MockHttpServletRequestBuilder verifyOtp(String email, String otp) {
        return post("/api/auth/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"otp\":\"" + otp + "\"}");
    }

    private LearnerSlot slot(String code, String pin, SlotStatus status) {
        Account owner = new Account();
        owner.setEmail("slot-chu-" + System.nanoTime() + "@test.local");
        owner.setDisplayName("Chu slot");
        owner.setCreatedAt(Instant.now(FIXED_CLOCK));
        owner = accountRepo.save(owner);

        LearnerGroup g = new LearnerGroup();
        g.setOwner(owner);
        g.setContext(LearningContext.FAMILY);
        g.setOpenContext(LearningContext.FAMILY);
        g.setName("Nha test");
        g.setSlotLimit(4);
        g.setOpenedAt(Instant.now(FIXED_CLOCK));
        g = groupRepo.save(g);

        LearnerSlot s = new LearnerSlot();
        s.setGroup(g);
        s.setCode(code);
        s.setPinHash(encoder.encode(pin));
        s.setDisplayName("Be");
        s.setStatus(status);
        s.setFailedAttempts(0);
        s.setCreatedAt(Instant.now(FIXED_CLOCK));
        return slotRepo.save(s);
    }

    private static String registerJson(String email) {
        return "{\"email\":\"" + email + "\",\"phone\":\"0900000000\","
                + "\"password\":\"matkhau123\",\"displayName\":\"Nguyen Test\"}";
    }

    private static MockHttpServletRequestBuilder login(String email, String password) {
        return post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
    }

    private static MockHttpServletRequestBuilder loginSlot(String code, String pin) {
        return post("/api/slots/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"pin\":\"" + pin + "\"}");
    }

    /** Body mà FE gửi cho nút Google (xem context Firebase 04/10, mục 5). */
    private static String googleLoginJson(String provider, String idToken) {
        return "{\"provider\":\"" + provider + "\",\"idToken\":\"" + idToken + "\"}";
    }

    private static MockHttpServletRequestBuilder loginWithGoogle(String provider, String idToken) {
        return post("/api/auth/login/google")
                .contentType(MediaType.APPLICATION_JSON)
                .content(googleLoginJson(provider, idToken));
    }

    private static String extractJwt(String body) {
        Matcher m = Pattern.compile("\"accessToken\":\"([^\"]+)\"").matcher(body);
        assertThat(m.find()).as("phai co accessToken").isTrue();
        return m.group(1);
    }

    /** Đọc thẳng claim scope ra chuỗi, không gọi endpoint nào — scope sai chứ không phải 403 sai. */
    private static String extractScope(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Matcher m = Pattern.compile("\"scope\":\"([^\"]*)\"").matcher(payload);
            assertThat(m.find()).as("token phai co claim scope: " + payload).isTrue();
            return m.group(1);
        } catch (IllegalArgumentException e) {
            throw new AssertionError("token khong phai JWT base64url hop le", e);
        }
    }

    /** Bắt mã OTP GỐC trong lá mail mới nhất — nơi duy nhất nó còn tồn tại sau khi băm BCrypt. */
    private String tokenFromMail() {
        assertThat(mailCatcher.sent).isNotEmpty();
        Matcher m = OTP_IN_MAIL.matcher(lastMail().body());
        assertThat(m.find()).as("mail phai co ma OTP 6 so").isTrue();
        return m.group(1);
    }

    private OutgoingMail lastMail() {
        return mailCatcher.sent.get(mailCatcher.sent.size() - 1);
    }

    /**
     * Bắt mọi lá OutgoingMail mà service phát ra. Dùng listener thật, không mock MailService:
     * thay bean bằng mock sẽ làm mất việc đăng ký @TransactionalEventListener, không bắt được
     * sự kiện nào.
     */
    static class MailCatcher {
        final List<OutgoingMail> sent = new CopyOnWriteArrayList<>();

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void receive(OutgoingMail m) {
            sent.add(m);
        }
    }

    /**
     * Thay bean kiểm ID token Firebase bằng stub: test đăng nhập Google không được gọi Google
     * thật (chữ ký thật do FirebaseIdTokenDecoderTest kiểm riêng, cũng không gọi mạng).
     */
    static class FakeGoogleDecoder implements FirebaseIdTokenDecoder {
        /** null = token không kiểm được. */
        FirebaseUser user;

        @Override
        public FirebaseUser decode(String idToken) {
            if (user == null) {
                throw new AppException(ErrorCode.BAD_CREDENTIALS, "ID token của Firebase không hợp lệ");
            }
            return user;
        }
    }

    /** A frozen clock a test can move forward (every test starts at FIXED_CLOCK, see resetMailbox). */
    static class MutableClock extends Clock {
        volatile Instant now = FIXED_CLOCK.instant();

        @Override
        public java.time.ZoneId getZone() {
            return ClockConfig.VN;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class TestConfig {

        /** Đồng hồ đóng băng để kiểm hết hạn và khoá 15 phút mà không phải chờ; test nào cần thì đẩy kim. */
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }

        @Bean
        MailCatcher thu() {
            return new MailCatcher();
        }

        /** @Primary vì ngoài đây còn bean thật; khai kiểu FakeGoogleDecoder để test ghi thẳng dữ liệu vào. */
        @Bean
        @Primary
        FakeGoogleDecoder fakeGoogle() {
            return new FakeGoogleDecoder();
        }
    }
}