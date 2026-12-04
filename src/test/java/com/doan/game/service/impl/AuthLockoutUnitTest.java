package com.doan.game.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.doan.game.DTO.request.LoginRequest;
import com.doan.game.DTO.response.TokenResponse;
import com.doan.game.entity.Account;
import com.doan.game.entity.Credential;
import com.doan.game.enums.AuthProvider;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Report 5 Unit Test UT-03: {@code AuthServiceImpl#authenticatePassword(req)} (private) against BR-04 (five consecutive
 * wrong passwords lock the account for 15 minutes; while locked even the correct password is refused with 3016; a wrong
 * password gives 3002; a correct sign-in breaks the run of wrong passwords). Exercised through the public {@code login}.
 * The consecutive-failure counter lives in the JPQL UPDATE {@code AccountRepository#recordFailedPassword}, so
 * repositories are real on H2 ({@code @DataJpaTest}, each test rolled back); other collaborators are mocked. Real
 * BCryptPasswordEncoder. Verified account a@test.local, password Correct-pass-1, 0 failed attempts. History sign-ins
 * happen at T0 = 2026-10-02T03:00:00Z (their errors are swallowed); the checked sign-in happens at {@code elapsed}.
 * Time windows are half-open: unlocked at exactly T0+15:00. One method per UTCID of sheet "UT-03"; expected values come
 * from BR-04, not from the implementation.
 */
@DataJpaTest
class AuthLockoutUnitTest {

    private static final Instant T0 = Instant.parse("2026-10-02T03:00:00Z");
    private static final PasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final String EMAIL = "a@test.local";
    private static final String CORRECT = "Correct-pass-1";
    private static final String WRONG = "Wrong-pass-1";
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
    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        TokenService tokenService = mock(TokenService.class);
        when(tokenService.issueForAccount(any(), anySet(), anyInt())).thenReturn(SIGNED_IN);
        service = new AuthServiceImpl(accountRepo, credentialRepo, tokenRepo, mock(AccountRoleRepository.class),
                mock(RoleGrantLogRepository.class), mock(EntitlementService.class), tokenService, ENCODER, clock,
                mock(ApplicationEventPublisher.class), mock(FirebaseIdTokenDecoder.class), new TransactionTemplate(txManager));

        Account a = new Account();
        a.setEmail(EMAIL);
        a.setDisplayName("Lockout");
        a.setEmailVerifiedAt(T0.minus(Duration.ofDays(1)));
        a.setFailedAttempts(0);
        a.setCreatedAt(T0.minus(Duration.ofDays(1)));
        a = accountRepo.save(a);

        Credential c = new Credential();
        c.setAccount(a);
        c.setProvider(AuthProvider.PASSWORD);
        c.setSubject(EMAIL);
        c.setPasswordHash(ENCODER.encode(CORRECT));
        c.setCreatedAt(T0.minus(Duration.ofDays(1)));
        credentialRepo.saveAndFlush(c);
    }

    /** {@code history}: chuỗi W (sai) / C (đúng) đăng nhập ở T0, lỗi bị nuốt; rồi đăng nhập {@code password} ở {@code elapsed}. */
    private TokenResponse signIn(String history, String password, Duration elapsed) {
        clock.now = T0;
        for (char step : history.toCharArray()) {
            String p = step == 'W' ? WRONG : CORRECT;
            try {
                service.login(new LoginRequest(EMAIL, p));
            } catch (AppException ignored) {
                // chỉ để dựng trạng thái
            }
        }
        clock.now = T0.plus(elapsed);
        return service.login(new LoginRequest(EMAIL, password));
    }

    private void assertSignedIn(String history, String password, Duration elapsed) {
        assertEquals(SIGNED_IN, signIn(history, password, elapsed));
    }

    private void assertRefused(String history, String password, Duration elapsed, int code) {
        AppException ex = assertThrows(AppException.class, () -> signIn(history, password, elapsed));
        assertEquals(code, ex.getErrorCode().getCode());
    }

    private static Duration at(int minutes, int seconds) {
        return Duration.ofMinutes(minutes).plusSeconds(seconds);
    }

    @Test
    @DisplayName("UTCID01 N no history, correct password, T0 -> signed in")
    void utcid01() {
        assertSignedIn("", CORRECT, Duration.ZERO);
    }

    @Test
    @DisplayName("UTCID02 A no history, wrong password, T0 -> 3002")
    void utcid02() {
        assertRefused("", WRONG, Duration.ZERO, 3002);
    }

    @Test
    @DisplayName("UTCID03 B Wx4 then correct, T0 -> signed in")
    void utcid03() {
        assertSignedIn("WWWW", CORRECT, Duration.ZERO);
    }

    @Test
    @DisplayName("UTCID04 B Wx5 then correct, T0 -> 3016 (locked)")
    void utcid04() {
        assertRefused("WWWWW", CORRECT, Duration.ZERO, 3016);
    }

    @Test
    @DisplayName("UTCID05 B Wx6 then correct, T0 -> 3016 (locked)")
    void utcid05() {
        assertRefused("WWWWWW", CORRECT, Duration.ZERO, 3016);
    }

    @Test
    @DisplayName("UTCID06 B Wx4, C, W then correct, T0 -> signed in (run broken)")
    void utcid06() {
        assertSignedIn("WWWWCW", CORRECT, Duration.ZERO);
    }

    @Test
    @DisplayName("UTCID07 B Wx5 then correct at T0+14:59 -> 3016 (still locked)")
    void utcid07() {
        assertRefused("WWWWW", CORRECT, at(14, 59), 3016);
    }

    @Test
    @DisplayName("UTCID08 B Wx5 then correct at exactly T0+15:00 -> signed in (half-open)")
    void utcid08() {
        assertSignedIn("WWWWW", CORRECT, at(15, 0));
    }

    @Test
    @DisplayName("UTCID09 B Wx5 then correct at T0+15:01 -> signed in")
    void utcid09() {
        assertSignedIn("WWWWW", CORRECT, at(15, 1));
    }

    @Test
    @DisplayName("UTCID10 A no history, null password, T0 -> 3002")
    void utcid10() {
        assertRefused("", null, Duration.ZERO, 3002);
    }

    @Test
    @DisplayName("UTCID11 B Wx5 then wrong at T0+15:00 -> 3002 (lock over, just wrong)")
    void utcid11() {
        assertRefused("WWWWW", WRONG, at(15, 0), 3002);
    }
}
