package com.green.keyboard_project;

import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * AUTH-009 회원탈퇴 시 패스워드리스 등록 해제 통합 테스트
 * 해제 요청은 탈퇴가 DB에 확정된(커밋된) 뒤에만 가야 하므로, 테스트 전체를 롤백하는 @Transactional을 쓰지 않고
 * 실제로 커밋한 뒤 확인하고, 만든 회원은 테스트가 끝나면 지움
 */
@SpringBootTest
class PasswordlessWithdrawalIntegrationTests {

    static final String PASSWORD = "Keyboard123";

    @Autowired UserService userService;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean PasswordlessClient client;

    final List<Integer> createdUserIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        createdUserIds.forEach(users::deleteById);
    }

    // 테스트마다 다른 이메일로 회원을 만들어 커밋함
    User createMember() {
        User user = new User();
        user.setEmail("pwless-withdraw-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com");
        user.setPassword(passwords.encode(PASSWORD));
        user.setName("테스트 회원");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        User saved = users.saveAndFlush(user);
        createdUserIds.add(saved.getUserId());
        return saved;
    }

    boolean isDeleted(User user) {
        return users.findById(user.getUserId()).orElseThrow().isDeleted();
    }

    @Test
    void registeredMemberIsUnlinkedOnlyAfterCommit() {
        User member = createMember();
        String email = member.getEmail();
        given(client.isRegistered(email)).willReturn(true);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            userService.withdraw(member.getUserId(), PASSWORD);
            // 아직 커밋 전이라 해제 요청을 보내지 않음
            verify(client, never()).withdraw(anyString());
        });

        // 커밋 후에는 탈퇴 전 이메일로 해제 요청 (탈퇴하면 DB 이메일은 바뀌므로)
        verify(client).withdraw(email);
        assertThat(isDeleted(member)).isTrue();
    }

    @Test
    void notRegisteredMemberIsNotUnlinked() {
        User member = createMember();
        given(client.isRegistered(member.getEmail())).willReturn(false);

        userService.withdraw(member.getUserId(), PASSWORD);

        verify(client, never()).withdraw(anyString());
        assertThat(isDeleted(member)).isTrue();
    }

    @Test
    void servingApiFailureDoesNotUndoWithdrawal() {
        User member = createMember();
        given(client.isRegistered(member.getEmail())).willReturn(true);
        willThrow(new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "해제 요청 실패: HttpTimeoutException"))
                .given(client).withdraw(member.getEmail());

        // 해제가 실패해도 탈퇴 요청은 성공으로 끝남
        assertThatCode(() -> userService.withdraw(member.getUserId(), PASSWORD)).doesNotThrowAnyException();
        assertThat(isDeleted(member)).isTrue();
    }

    @Test
    void failedWithdrawalDoesNotUnlink() {
        User member = createMember();

        assertThatThrownBy(() -> userService.withdraw(member.getUserId(), "WrongPassword1"))
                .isInstanceOf(AuthorizationFailureException.class);

        verifyNoInteractions(client);
        assertThat(isDeleted(member)).isFalse();
    }

    @Test
    void rolledBackWithdrawalDoesNotUnlink() {
        User member = createMember();
        given(client.isRegistered(member.getEmail())).willReturn(true);

        // 탈퇴 처리 뒤 다른 이유로 트랜잭션이 롤백되는 경우
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            userService.withdraw(member.getUserId(), PASSWORD);
            status.setRollbackOnly();
        });

        verifyNoInteractions(client);
        assertThat(isDeleted(member)).isFalse();
    }
}
