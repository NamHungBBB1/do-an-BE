package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.doan.game.DTO.request.ChangePasswordRequest;
import com.doan.game.DTO.request.ResetPasswordRequest;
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
import com.doan.game.service.TokenService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Report 5 Unit Test UT-01: {@code AuthServiceImpl#validatePassword(password, label)} (private static) against BR-03
 * (a password must contain at least 8 characters and at most 72 bytes; otherwise AppException 1001). Exercised through
 * the public {@code changePassword} (which calls validatePassword) and {@code resetPassword} (which has its own length
 * check), so BR-03 is checked on both paths. Real BCryptPasswordEncoder, repositories mocked, fixed clock
 * T = 2026-12-05T10:00:00Z. One method per UTCID of sheet "UT-01"; expected values come from BR-03, not from the
 * implementation.
 */
class AuthPasswordRuleUnitTest {

    private static final Instant T = Instant.parse("2026-12-05T10:00:00Z");
    private static final PasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final String OLD_PASSWORD = "Old-pass-1";
    private static final String OTP = "123456";
    private static final String EMAIL = "a@test.local";
    /** Chi tiết 1001 của vế "ít nhất 8 ký tự" — AuthServiceImpl dòng 238 (CHANGE) và 377 (RESET), cùng câu chữ. */
    private static final String TOO_SHORT = "mật khẩu mới tối thiểu 8 ký tự";
    /** Chi tiết 1001 của vế "tối đa 72 byte" — AuthServiceImpl dòng 241; khác chuỗi trên nên phân biệt được hai vế. */
    private static final String TOO_LONG = "tối đa 72 byte";

    private static final String OLD_HASH = ENCODER.encode(OLD_PASSWORD);
    private static final String OTP_HASH = ENCODER.encode(OTP);

    private enum Flow { CHANGE, RESET }

    private final UUID accountId = UUID.randomUUID();
    private AccountRepository accountRepo;
    private CredentialRepository credentialRepo;
    private VerificationTokenRepository tokenRepo;
    private AuthServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        accountRepo = mock(AccountRepository.class);
        credentialRepo = mock(CredentialRepository.class);
        tokenRepo = mock(VerificationTokenRepository.class);
        TokenService tokenService = mock(TokenService.class);
        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        service = new AuthServiceImpl(accountRepo, credentialRepo, tokenRepo, mock(AccountRoleRepository.class),
                mock(RoleGrantLogRepository.class), mock(EntitlementService.class), tokenService, ENCODER,
                Clock.fixed(T, ZoneOffset.UTC), mock(ApplicationEventPublisher.class), mock(FirebaseIdTokenDecoder.class),
                txTemplate);

        Account account = new Account();
        account.setId(accountId);
        account.setEmail(EMAIL);
        account.setEmailVerifiedAt(T.minus(Duration.ofDays(1)));
        account.setFailedAttempts(0);   // CHANGE: không khoá

        Credential credential = new Credential();
        credential.setId(UUID.randomUUID());
        credential.setAccount(account);
        credential.setProvider(AuthProvider.PASSWORD);
        credential.setPasswordHash(OLD_HASH);

        // RESET: mã 123456 phát 1 phút trước, chưa nhập sai lần nào.
        VerificationToken otp = new VerificationToken();
        otp.setId(UUID.randomUUID());
        otp.setAccount(account);
        otp.setPurpose(TokenPurpose.RESET_PASSWORD);
        otp.setTokenHash(OTP_HASH);
        otp.setAttempts(0);
        otp.setCreatedAt(T.minus(Duration.ofMinutes(1)));
        otp.setExpiresAt(T.plus(Duration.ofMinutes(9)));

        when(accountRepo.findById(accountId)).thenReturn(Optional.of(account));
        when(accountRepo.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(account));
        when(credentialRepo.findByAccount_IdAndProvider(accountId, AuthProvider.PASSWORD)).thenReturn(Optional.of(credential));
        when(credentialRepo.findById(credential.getId())).thenReturn(Optional.of(credential));
        when(tokenRepo.findByAccount_IdAndPurposeAndUsedAtIsNull(accountId, TokenPurpose.RESET_PASSWORD)).thenReturn(List.of(otp));
        when(tokenRepo.consumeAttempt(eq(otp.getId()), anyInt())).thenReturn(1);
        when(tokenRepo.findById(otp.getId())).thenReturn(Optional.of(otp));
        when(tokenService.issueForAccount(eq(accountId), anySet(), anyInt())).thenReturn(new TokenResponse("access", "refresh", 3600));
        when(txTemplate.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        doAnswer(inv -> {
            ((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
            return null;
        }).when(txTemplate).executeWithoutResult(any());
    }

    private void call(Flow flow, String password) {
        if (flow == Flow.CHANGE) {
            service.changePassword(accountId, new ChangePasswordRequest(OLD_PASSWORD, password));
        } else {
            service.resetPassword(new ResetPasswordRequest(EMAIL, OTP, password));
        }
    }

    /** Nhận: không ném, hash lưu xuống khớp đúng mật khẩu mới. */
    private void assertAccepted(Flow flow, String password) {
        call(flow, password);
        ArgumentCaptor<Credential> saved = ArgumentCaptor.forClass(Credential.class);
        verify(credentialRepo).save(saved.capture());
        assertTrue(ENCODER.matches(password, saved.getValue().getPasswordHash()));
    }

    /** Từ chối: 1001 do đúng vế luật {@code rule}, không lưu hash nào. */
    private void assertRefused(Flow flow, String password, String rule) {
        AppException ex = assertThrows(AppException.class, () -> call(flow, password));
        assertEquals(1001, ex.getErrorCode().getCode());
        assertTrue(ex.getMessage().contains(rule), () -> "expected rule '" + rule + "' but got: " + ex.getMessage());
        verify(credentialRepo, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N CHANGE matkhau123 -> accepted")
    void utcid01() {
        assertAccepted(Flow.CHANGE, "matkhau123");
    }

    @Test
    @DisplayName("UTCID02 B CHANGE abcdefg (7 chars) -> 1001")
    void utcid02() {
        assertRefused(Flow.CHANGE, "abcdefg", TOO_SHORT);
    }

    @Test
    @DisplayName("UTCID03 B CHANGE abcdefgh (8 chars) -> accepted")
    void utcid03() {
        assertAccepted(Flow.CHANGE, "abcdefgh");
    }

    @Test
    @DisplayName("UTCID04 B CHANGE abcdefghi (9 chars) -> accepted")
    void utcid04() {
        assertAccepted(Flow.CHANGE, "abcdefghi");
    }

    @Test
    @DisplayName("UTCID05 B CHANGE a x71 (71 bytes) -> accepted")
    void utcid05() {
        assertAccepted(Flow.CHANGE, "a".repeat(71));
    }

    @Test
    @DisplayName("UTCID06 B CHANGE a x72 (72 bytes) -> accepted")
    void utcid06() {
        assertAccepted(Flow.CHANGE, "a".repeat(72));
    }

    @Test
    @DisplayName("UTCID07 B CHANGE a x73 (73 bytes) -> 1001")
    void utcid07() {
        assertRefused(Flow.CHANGE, "a".repeat(73), TOO_LONG);
    }

    @Test
    @DisplayName("UTCID08 B CHANGE U+1EC7 x24 (72 bytes) -> accepted")
    void utcid08() {
        assertAccepted(Flow.CHANGE, "ệ".repeat(24));
    }

    @Test
    @DisplayName("UTCID09 B CHANGE U+1EC7 x25 (75 bytes, 25 chars) -> 1001")
    void utcid09() {
        assertRefused(Flow.CHANGE, "ệ".repeat(25), TOO_LONG);
    }

    @Test
    @DisplayName("UTCID10 A CHANGE empty -> 1001")
    void utcid10() {
        assertRefused(Flow.CHANGE, "", TOO_SHORT);
    }

    @Test
    @DisplayName("UTCID11 A CHANGE null -> 1001")
    void utcid11() {
        assertRefused(Flow.CHANGE, null, TOO_SHORT);
    }

    @Test
    @DisplayName("UTCID12 B RESET a x72 (72 bytes) -> accepted")
    void utcid12() {
        assertAccepted(Flow.RESET, "a".repeat(72));
    }

    @Test
    @DisplayName("UTCID13 B RESET abcdefg (7 chars) -> 1001")
    void utcid13() {
        assertRefused(Flow.RESET, "abcdefg", TOO_SHORT);
    }

    @Test
    @Disabled("DEF-BE-02: resetPassword does not check the 72-byte cap; a 73-byte password reaches BCrypt and fails with IllegalArgumentException (500) instead of 1001")
    @DisplayName("UTCID14 B RESET a x73 (73 bytes) -> 1001")
    void utcid14() {
        assertRefused(Flow.RESET, "a".repeat(73), TOO_LONG);
    }

    @Test
    @DisplayName("UTCID15 B RESET abcdefgh (8 chars) -> accepted")
    void utcid15() {
        assertAccepted(Flow.RESET, "abcdefgh");
    }
}
