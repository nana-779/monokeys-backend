package com.green.keyboard_project.service.passwordless;

import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessLoginTicket;
import com.green.keyboard_project.config.passwordless.PasswordlessRegistration;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginResponse;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.AuthService;
import com.green.keyboard_project.service.LoginAttemptService;
import org.springframework.stereotype.Service;

// AUTH-009 패스워드리스 (서빙 API 호출 방식)
// 등록 여부는 DB에 따로 두지 않고 매번 서빙 API(status)로 확인함 (기록이 인증 서버 한 곳에만 있어 어긋날 일이 없음)
@Service
public class PasswordlessService {

    // 패스워드리스를 쓸 수 없는 회원은 일반 로그인 실패와 같은 문구로 통일 (가입 여부·회원 종류를 알 수 없게)
    static final String UNAVAILABLE_MESSAGE = AuthService.LOGIN_FAILED;

    private final UserRepository users;
    private final SocialAccountRepository socialAccounts;
    private final PasswordlessClient client;
    private final PasswordlessLoginStore loginStore;
    private final LoginAttemptService loginAttempts;

    public PasswordlessService(UserRepository users, SocialAccountRepository socialAccounts, PasswordlessClient client,
                               PasswordlessLoginStore loginStore, LoginAttemptService loginAttempts) {
        this.users = users;
        this.socialAccounts = socialAccounts;
        this.client = client;
        this.loginStore = loginStore;
        this.loginAttempts = loginAttempts;
    }

    // 등록 여부 조회 (로그인한 회원)
    public boolean isRegistered(int userId) {
        return client.isRegistered(eligibleEmail(userId));
    }

    // 등록 QR 발급 (로그인한 회원, 아직 등록 안 된 경우만)
    public PasswordlessRegistration register(int userId) {
        String email = eligibleEmail(userId);
        if (client.isRegistered(email)) {
            throw new ResourceConflictException("이미 패스워드리스에 등록되어 있습니다.");
        }
        return client.register(email);
    }

    // 등록 해제 (로그인한 회원, 등록된 경우만)
    public void unregister(int userId) {
        String email = eligibleEmail(userId);
        if (!client.isRegistered(email)) {
            throw new ResourceConflictException("패스워드리스에 등록되어 있지 않습니다.");
        }
        client.withdraw(email);
    }

    // 로그인 요청 (로그인 전, 이메일만 입력) → 회원 앱으로 승인 요청을 보내고 대기 토큰을 돌려줌
    // - 쓸 수 없는 경우(가입 안 됨·탈퇴·카카오·관리자·패스워드리스 미등록)는 모두 일반 로그인 실패와 같은 401 문구
    // - 비밀번호를 여러 번 틀려 잠긴 이메일은 일반 로그인과 같게 429
    // - 실패는 횟수에 넣지 않음 (맞힐 비밀번호가 없고, 남의 이메일로 비밀번호 로그인까지 잠그지 못하게)
    // - 대신 같은 이메일은 30초에 한 번만 요청 가능 (승인 알림을 계속 보내는 공격 방지)
    public PasswordlessLoginResponse requestLogin(String email, String ip) {
        loginAttempts.checkNotLocked(email);

        User user = users.findByEmail(email).orElse(null);
        // 서빙 API에는 DB에 저장된 이메일을 보냄 (등록할 때와 같은 userId가 되도록)
        // 가입 안 된 이메일도 등록 여부를 똑같이 물어봐서, 응답 시간으로 가입 여부가 드러나지 않게 함
        boolean registered = client.isRegistered(user != null ? user.getEmail() : email);
        if (!registered || user == null || user.isDeleted() || excluded(user)) {
            throw new UnauthenticatedException(UNAVAILABLE_MESSAGE);
        }

        loginStore.reserveRequest(user.getEmail());
        try {
            PasswordlessLoginTicket ticket = client.requestLogin(user.getEmail(), ip);
            // 서빙 API 세션 ID는 서버에만 두고, 화면에는 랜덤 대기 토큰만 줌
            String pendingToken = loginStore.save(user.getEmail(), ticket.sessionId(), ticket.term());
            return new PasswordlessLoginResponse(pendingToken, ticket.servicePassword(),
                    PasswordlessLoginStore.holdSeconds(ticket.term()));
        } catch (RuntimeException e) {
            // 요청이 실패하면 알림이 가지 않았으므로 30초를 기다리지 않고 바로 다시 시도할 수 있게 함
            loginStore.releaseRequest(user.getEmail());
            throw e;
        }
    }

    // 패스워드리스를 쓸 수 있는 회원인지 확인하고 이메일을 돌려줌
    // - 탈퇴 회원: 로그인 정보 오류 (401)
    // - 카카오 회원: 우리 사이트 비밀번호가 없어 본인 확인을 할 수 없으므로 사용 불가 (403, 통일 문구)
    // - 관리자: 패스워드리스 대상이 아님 (403, 통일 문구)
    private String eligibleEmail(int userId) {
        User user = users.findById(userId)
                .filter(found -> !found.isDeleted())
                .orElseThrow(() -> new UnauthenticatedException("로그인 정보를 다시 확인해 주세요."));
        if (excluded(user)) {
            throw new AuthorizationFailureException(UNAVAILABLE_MESSAGE);
        }
        return user.getEmail();
    }

    // 패스워드리스 대상이 아닌 회원 (관리자, 카카오 회원)
    // 관리자는 등록한 기기가 없으면 로그인할 수 없게 되므로 패스워드리스를 쓰지 않음
    private boolean excluded(User user) {
        return user.getRole() == User.RoleType.ADMIN || socialAccounts.existsByUser_UserId(user.getUserId());
    }
}
