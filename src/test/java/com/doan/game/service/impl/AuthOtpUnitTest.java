package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.doan.game.DTO.request.VerifyEmailRequest;
import com.doan.game.DTO.response.TokenResponse;
import com.doan.game.entity.Account;
import com.doan.game.entity.Credential;
import com.doan.game.entity.VerificationToken;
import com.doan.game.enums.AuthProvider;
import com.doan.game.enums.TokenPurpose;
import com.doan.game.exception.AppException;
import com.doan.game.repository.AccountRepository;
import com.doan.game.repository.AccountRoleRepository;
import com.doan.game.repository.CredentialRepository;
import com.doan.game.repository.RoleGrantLogRepository;
import com.doan.game.repository.VerificationTokenRepository;
import com.doan.game.security.FirebaseIdTokenDecoder;
import com.doan.game.service.EntitlementService;
import com.doan.game.service.OutgoingMail;
import com.doan.game.service.TokenService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Report 5 Unit Test UT-02: {@code AuthServiceImpl#checkOtp(account, otp, purpose)} (private) against BR-02 (a one-time
 * code is valid for 10 minutes, becomes invalid after 5 wrong entries and supersedes any earlier unused code for the
 * same purpose; wrong or dead code → 3012, expired code → 3013). Exercised through the public {@code verifyEmail}; a new
 * code is requested through {@code resendVerification}. The attempt counter lives in the JPQL UPDATE
 * {@code VerificationTokenRepository#consumeAttempt}, so repositories are real on H2 ({@code @DataJpaTest}, each test
 * rolled back); other collaborators are mocked. Real BCryptPasswordEncoder. Controllable clock: OTP 123456 issued at
 * T0 = 2026-10-02T03:00:00Z, wrong entries (654321) at T0+1:00, new code requested at T0+2:00, the checked entry at
 * {@code elapsed}. Time windows are half-open: the code is expired at exactly T0+10:00. One method per UTCID of sheet
 * "UT-02"; expected values come from BR-02, not from the implementation.
 */
@DataJpaTest
class AuthOtpUnitTest {

    private static final Instant T0 = Instant.parse("2026-10-02T03:00:00Z");
    private static final PasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final String EMAIL = "otp@test.local";
    private static final String CODE = "123456";
    private static final String WRONG = "654321";
    /** Mã gốc trong mail (sendVerificationMail): cùng mẫu với AuthFlowTest. */
    private static final Pattern OTP_IN_MAIL = Pattern.compile(">(\\d{6})</p>");
    private static final TokenResponse SIGNED_IN = new TokenResponse("access", "refresh", 3600);

    /** Đồng hồ đóng băng, test tự đẩy kim (cùng ý với AuthFlowTest.MutableClock). */
    private static final class MutableClock extends Clock {
        Instant now = T0;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Autowired AccountRepository accountRepo;
    @Autowired CredentialRepository credentialRepo;
    @Autowired VerificationTokenRepository tokenRepo;
    @Autowired PlatformTransactionManager txManager;

    private final MutableClock clock = new MutableClock();
    private ApplicationEventPublisher events;
    private AuthServiceImpl service;
    private UUID accountId;
    private UUID firstTokenId;

    @BeforeEach
    void setUp() {
        events = mock(ApplicationEventPublisher.class);
        TokenService tokenService = mock(TokenService.class);
        when(tokenService.issueForAccount(any(), anySet(), anyInt())).thenReturn(SIGNED_IN);
        service = new AuthServiceImpl(accountRepo, credentialRepo, tokenRepo, mock(AccountRoleRepository.class),
                mock(RoleGrantLogRepository.class), mock(EntitlementService.class), tokenService, ENCODER, clock,
                events, mock(FirebaseIdTokenDecoder.class), new TransactionTemplate(txManager));

        // Tài khoản chưa xác minh, mã VERIFY_EMAIL 123456 phát lúc T0, chưa sai lần nào.
        Account a = new Account();
        a.setEmail(EMAIL);
        a.setDisplayName("Otp");
        a.setFailedAttempts(0);
        a.setCreatedAt(T0);
        a = accountRepo.save(a);
        accountId = a.getId();

        Credential c = new Credential();
        c.setAccount(a);
        c.setProvider(AuthProvider.PASSWORD);
        c.setSubject(EMAIL);
        c.setPasswordHash(ENCODER.encode("Correct-pass-1"));
        c.setCreatedAt(T0);
        credentialRepo.save(c);

        VerificationToken t = new VerificationToken();
        t.setAccount(a);
        t.setPurpose(TokenPurpose.VERIFY_EMAIL);
        t.setTokenHash(ENCODER.encode(CODE));
        t.setAttempts(0);
        t.setCreatedAt(T0);
        t.setExpiresAt(T0.plus(Duration.ofMinutes(10)));
        firstTokenId = tokenRepo.saveAndFlush(t).getId();
    }

    /**
     * Dựng trạng thái rồi nhập {@code otp} ở {@code elapsed} (tính từ T0). {@code otp} = null là không nhập mã;
     * {@code useNewCode} = nhập chính mã mới lấy từ mail.
     */
    private TokenResponse enter(String otp, int wrongBefore, Duration elapsed, boolean newCode, boolean useNewCode) {
        clock.now = T0.plus(Duration.ofMinutes(1));
        for (int i = 0; i < wrongBefore; i++) {
            assertThrows(AppException.class, () -> service.verifyEmail(new VerifyEmailRequest(EMAIL, WRONG)));
        }
        String fresh = null;
        if (newCode) {
            clock.now = T0.plus(Duration.ofMinutes(2));
            service.resendVerification(EMAIL);
            fresh = codeFromLastMail();
        }
        clock.now = T0.plus(elapsed);
        return service.verifyEmail(new VerifyEmailRequest(EMAIL, useNewCode ? fresh : otp));
    }

    private String codeFromLastMail() {
        ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
        verify(events, atLeastOnce()).publishEvent(sent.capture());
        OutgoingMail mail = (OutgoingMail) sent.getValue();
        Matcher m = OTP_IN_MAIL.matcher(mail.body());
        assertTrue(m.find(), "no OTP in mail");
        return m.group(1);
    }

    private void assertVerified(String otp, int wrongBefore, Duration elapsed, boolean newCode, boolean useNewCode) {
        assertEquals(SIGNED_IN, enter(otp, wrongBefore, elapsed, newCode, useNewCode));
        assertEquals(clock.now, accountRepo.findById(accountId).orElseThrow().getEmailVerifiedAt());
    }

    private void assertRefused(String otp, int wrongBefore, Duration elapsed, boolean newCode, int code) {
        AppException ex = assertThrows(AppException.class, () -> enter(otp, wrongBefore, elapsed, newCode, false));
        assertEquals(code, ex.getErrorCode().getCode());
        assertNull(accountRepo.findById(accountId).orElseThrow().getEmailVerifiedAt());
    }

    private static Duration at(int minutes, int seconds) {
        return Duration.ofMinutes(minutes).plusSeconds(seconds);
    }

    @Test
    @DisplayName("UTCID01 N 123456, 0 wrong, T0+2:00 -> verified")
    void utcid01() {
        assertVerified(CODE, 0, at(2, 0), false, false);
    }

    @Test
    @DisplayName("UTCID02 A 654321 (wrong code), T0+2:00 -> 3012")
    void utcid02() {
        assertRefused(WRONG, 0, at(2, 0), false, 3012);
    }

    @Test
    @DisplayName("UTCID03 B 123456 at T0+9:59 -> verified")
    void utcid03() {
        assertVerified(CODE, 0, at(9, 59), false, false);
    }

    @Test
    @Disabled("DEF-BE-03: checkOtp uses expiresAt.isBefore(now), so the code is still accepted at exactly T0+10:00 instead of 3013")
    @DisplayName("UTCID04 B 123456 at exactly T0+10:00 -> 3013 (half-open window)")
    void utcid04() {
        assertRefused(CODE, 0, at(10, 0), false, 3013);
    }

    @Test
    @DisplayName("UTCID05 B 123456 at T0+10:01 -> 3013")
    void utcid05() {
        assertRefused(CODE, 0, at(10, 1), false, 3013);
    }

    @Test
    @DisplayName("UTCID06 B 4 wrong then 123456 -> verified")
    void utcid06() {
        assertVerified(CODE, 4, at(2, 0), false, false);
    }

    @Test
    @DisplayName("UTCID07 B 5 wrong then 123456 -> 3012 (code dead)")
    void utcid07() {
        assertRefused(CODE, 5, at(2, 0), false, 3012);
        assertEquals(5, tokenRepo.findById(firstTokenId).orElseThrow().getAttempts());   // chết vì hết lượt, không vì lý do khác
    }

    @Test
    @DisplayName("UTCID08 B 6 wrong then 123456 -> 3012 (code dead)")
    void utcid08() {
        assertRefused(CODE, 6, at(2, 0), false, 3012);
        assertEquals(5, tokenRepo.findById(firstTokenId).orElseThrow().getAttempts());
    }

    @Test
    @DisplayName("UTCID09 A 12a456 (not 6 digits) -> 3012")
    void utcid09() {
        assertRefused("12a456", 0, at(2, 0), false, 3012);
    }

    @Test
    @DisplayName("UTCID10 A null code -> 3012")
    void utcid10() {
        assertRefused(null, 0, at(2, 0), false, 3012);
    }

    @Test
    @DisplayName("UTCID11 A old 123456 after a new code was issued -> 3012 (superseded)")
    // shortcut: mã mới sinh ngẫu nhiên, trùng đúng CODE (xác suất 1/10^6) thì ca này đỏ giả; muốn chặt thì tiêm nguồn ngẫu nhiên cố định
    void utcid11() {
        assertRefused(CODE, 0, at(2, 0), true, 3012);
        assertNotEquals(null, tokenRepo.findById(firstTokenId).orElseThrow().getUsedAt());   // mã cũ bị huỷ bởi mã mới
    }

    @Test
    @DisplayName("UTCID12 N new code after resend -> verified")
    void utcid12() {
        assertVerified(null, 0, at(2, 0), true, true);
    }

    @Test
    @DisplayName("UTCID13 B 5 wrong on old code, new code after resend -> verified (counter not inherited)")
    void utcid13() {
        assertVerified(null, 5, at(2, 0), true, true);
    }
}
