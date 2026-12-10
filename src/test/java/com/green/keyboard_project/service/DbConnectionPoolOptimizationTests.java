package com.green.keyboard_project.service;

import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.RefreshTokenRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.email.ResendEmailService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=1000"
})
class DbConnectionPoolOptimizationTests {

    @TestConfiguration
    static class BlockingPasswordEncoderConfig {
        static volatile CountDownLatch enteredMatches;
        static volatile CountDownLatch releaseMatches;

        @Bean
        @Primary
        PasswordEncoder gatedPasswordEncoder() {
            PasswordEncoder delegate = new BCryptPasswordEncoder();
            return new PasswordEncoder() {
                @Override
                public String encode(CharSequence rawPassword) {
                    return delegate.encode(rawPassword);
                }

                @Override
                public boolean matches(CharSequence rawPassword, String encodedPassword) {
                    CountDownLatch entered = enteredMatches;
                    CountDownLatch release = releaseMatches;
                    if (entered != null && release != null) {
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("PasswordEncoder gate timed out");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        }
                    }
                    return delegate.matches(rawPassword, encodedPassword);
                }
            };
        }
    }

    @Autowired AuthService authService;
    @Autowired OrderService orderService;
    @Autowired UserRepository userRepository;
    @Autowired RefreshTokenRepository refreshTokenRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwordEncoder;
    @MockitoBean ResendEmailService mail;

    @Test
    void authLoginDoesNotHoldDbConnectionDuringPasswordHashing() throws Exception {
        String email = "pool-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        User user = new User();
        user.setEmail(email);
        user.setName("풀검증회원");
        user.setPassword(passwordEncoder.encode("Pass1234!"));
        user.setPhoneNumber("01012345678");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        userRepository.saveAndFlush(user);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BlockingPasswordEncoderConfig.enteredMatches = entered;
        BlockingPasswordEncoderConfig.releaseMatches = release;

        try {
            try (var pool = Executors.newSingleThreadExecutor()) {
                var loginFuture = pool.submit(() -> authService.login(email, "Pass1234!"));
                try {
                    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

                    // 전체 DB 커넥션 풀 크기가 1개뿐이어도, BCrypt 검증 중인 로그인 스레드가 커넥션을 잡고 있지 않아 즉시 쿼리가 성공해야 한다
                    long countWhileHashing = userRepository.count();
                    assertThat(countWhileHashing).isPositive();

                    release.countDown();
                    AuthService.LoginResult result = loginFuture.get(5, TimeUnit.SECONDS);
                    assertThat(result.accessToken()).isNotBlank();
                    assertThat(result.refreshToken()).isNotBlank();
                } finally {
                    release.countDown();
                    BlockingPasswordEncoderConfig.enteredMatches = null;
                    BlockingPasswordEncoderConfig.releaseMatches = null;
                    try {
                        loginFuture.get(5, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                        // 테스트 실패 시에도 로그인 스레드가 DB 정리 전에 종료되도록 대기
                    }
                }
            }
        } finally {
            new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                    userRepository.findByEmail(email).ifPresent(saved -> {
                        refreshTokenRepository.deleteByUser(saved);
                        userRepository.delete(saved);
                    })
            );
        }
    }

    @Test
    void rejectsInvalidInputsBeforeAcquiringTransaction() throws Exception {
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch releaseConnection = new CountDownLatch(1);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var holderFuture = pool.submit(() -> {
                try (Connection ignored = dataSource.getConnection()) {
                    acquired.countDown();
                    assertThat(releaseConnection.await(5, TimeUnit.SECONDS)).isTrue();
                }
                return null;
            });

            try {
                assertThat(acquired.await(5, TimeUnit.SECONDS)).isTrue();

                long startedNanos = System.nanoTime();
                assertThatThrownBy(() -> authService.refresh("not-a-valid-jwt"))
                        .isInstanceOf(UnauthenticatedException.class);
                authService.logout(" ");
                assertThatThrownBy(() -> orderService.completePayment(null, "ORD-1", "key-1", 1000))
                        .isInstanceOf(UnauthenticatedException.class);
                assertThatThrownBy(() -> orderService.completePayment(1, " ", "key-1", 1000))
                        .isInstanceOf(InvalidStateException.class);
                assertThatThrownBy(() -> orderService.completePayment(1, "ORD-1", "key-1", 0))
                        .isInstanceOf(InvalidStateException.class);
                assertThatThrownBy(() -> orderService.failPayment(null, "ORD-1", "USER_CANCEL", "취소"))
                        .isInstanceOf(UnauthenticatedException.class);
                orderService.failPayment(1, " ", "USER_CANCEL", "취소");

                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
                assertThat(elapsedMs).isLessThan(500L);
            } finally {
                releaseConnection.countDown();
                holderFuture.get(5, TimeUnit.SECONDS);
            }
        }
    }
}
