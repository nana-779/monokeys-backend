package com.green.keyboard_project;

import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.security.WithdrawalAuth;
import com.green.keyboard_project.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 로그인 상태의 비밀번호 확인(탈퇴 전 재확인·비밀번호 변경·탈퇴) 실패 횟수 제한을 H2 환경에서 검증합니다.
 * 세 기능이 회원 번호 하나로 실패 횟수를 같이 세고, 15분 안에 5번 틀리면 5분 동안 모두 429가 되는지 확인합니다.
 */
@SpringBootTest
@Transactional
class PasswordAttemptLimitIntegrationTests {
    @Autowired PasswordEncoder passwords;
    @Autowired UserRepository users;
    @Autowired WebApplicationContext context;
    @MockitoBean WithdrawalAuth auth;
    MockMvc controller;   // 로그인 회원을 직접 넣어 컨트롤러만 확인
    final String password = "Keyboard123";

    @BeforeEach void setup() {
        controller = MockMvcBuilders.webAppContextSetup(context).build();
    }
    @AfterEach void clearSecurity() { SecurityContextHolder.clearContext(); }

    // ===== 테스트 도우미 =====

    int createMember() {
        var user = new User();
        user.setEmail("lock-" + UUID.randomUUID().toString().substring(0, 12) + "@example.com");
        user.setPassword(passwords.encode(password));
        user.setName("테스트 회원");
        user.setPhoneNumber("01012345678");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        user.setUpdatedAt(user.getCreatedAt());
        user = users.saveAndFlush(user);
        given(auth.isPasswordMember(user.getUserId())).willReturn(true);
        return user.getUserId();
    }

    void loginAs(int userId) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
    }

    ResultActions verify(String pw) throws Exception {
        return controller.perform(post("/api/users/me/verify-password").contentType("application/json")
                .content("{\"password\":\"" + pw + "\"}"));
    }

    ResultActions change(String current) throws Exception {
        return controller.perform(patch("/api/users/me/password").contentType("application/json")
                .content("{\"currentPassword\":\"" + current + "\",\"newPassword\":\"Newpass123\"}"));
    }

    ResultActions withdraw(String pw) throws Exception {
        return controller.perform(delete("/api/users/me").contentType("application/json")
                .content("{\"password\":\"" + pw + "\"}"));
    }

    // ===== 테스트 =====

    @Test void locksAllThreeFeaturesAfterFiveFailuresAcrossThem() throws Exception {
        int id = createMember();
        loginAs(id);

        // 세 기능을 바꿔 가며 틀려도 한 번호로 같이 셈: 재확인 2번 + 변경 2번 + 탈퇴 1번 = 5번
        verify("Wrong123").andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false));
        verify("Wrong123").andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(false));
        change("Wrong123").andExpect(status().isForbidden());
        change("Wrong123").andExpect(status().isForbidden());
        withdraw("Wrong123").andExpect(status().isForbidden());

        // 잠긴 뒤에는 맞는 비밀번호여도 세 기능 모두 429
        verify(password).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(UserService.PASSWORD_CONFIRM_LOCKED_MESSAGE));
        change(password).andExpect(status().isTooManyRequests());
        withdraw(password).andExpect(status().isTooManyRequests());

        // 잠금 중 요청은 아무것도 바꾸지 않음: 비밀번호 그대로, 탈퇴 안 됨
        User user = users.findById(id).orElseThrow();
        assertThat(passwords.matches(password, user.getPassword())).isTrue();
        assertThat(user.isDeleted()).isFalse();
    }

    @Test void showsFailedCountAndRemainingAttempts() throws Exception {
        int id = createMember();
        loginAs(id);
        verify("Wrong123").andExpect(jsonPath("$.data.verified").value(false))
                .andExpect(jsonPath("$.data.failedCount").value(1))
                .andExpect(jsonPath("$.data.remainingAttempts").value(4))
                .andExpect(jsonPath("$.data.maxAttempts").value(5));
        change("Wrong123").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("현재 비밀번호가 일치하지 않습니다. (2/5회 실패, 남은 시도 3회)"));
        withdraw("Wrong123").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("비밀번호가 일치하지 않습니다. (3/5회 실패, 남은 시도 2회)"));
        verify(password).andExpect(jsonPath("$.data.verified").value(true))
                .andExpect(jsonPath("$.data.failedCount").value(0))
                .andExpect(jsonPath("$.data.remainingAttempts").value(5));
    }

    @Test void correctPasswordResetsFailures() throws Exception {
        int id = createMember();
        loginAs(id);
        for (int i = 0; i < 4; i++) verify("Wrong123").andExpect(status().isOk());
        verify(password).andExpect(jsonPath("$.data.verified").value(true)); // 맞히면 기록 초기화

        // 초기화됐으므로 다시 4번 틀려도 잠기지 않음
        for (int i = 0; i < 4; i++) verify("Wrong123").andExpect(status().isOk());
        verify(password).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(true));
    }

    @Test void lockIsPerMember() throws Exception {
        int locked = createMember();
        int other = createMember();
        loginAs(locked);
        for (int i = 0; i < 5; i++) verify("Wrong123");
        verify(password).andExpect(status().isTooManyRequests());

        // 다른 회원은 영향 없음
        loginAs(other);
        verify(password).andExpect(status().isOk()).andExpect(jsonPath("$.data.verified").value(true));
    }
}
