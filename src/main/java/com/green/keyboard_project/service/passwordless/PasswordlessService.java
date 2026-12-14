package com.green.keyboard_project.service.passwordless;

import com.green.keyboard_project.config.passwordless.PasswordlessAuthResult;
import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessException;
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
import com.green.keyboard_project.service.passwordless.PasswordlessLoginStore.PendingLogin;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

// AUTH-009 패스워드리스 (서빙 API 호출 방식)
// 등록 여부는 DB에 따로 두지 않고 매번 서빙 API(status)로 확인함 (기록이 인증 서버 한 곳에만 있어 어긋날 일이 없음)
@Slf4j
@Service
public class PasswordlessService {

    // 패스워드리스를 쓸 수 없는 회원은 일반 로그인 실패와 같은 문구로 통일 (가입 여부·회원 종류를 알 수 없게)
    static final String UNAVAILABLE_MESSAGE = AuthService.LOGIN_FAILED;

    private final UserRepository users;
    private final SocialAccountRepository socialAccounts;
    private final PasswordlessClient client;
    private final PasswordlessLoginStore loginStore;
    private final LoginAttemptService loginAttempts;
    private final AuthService authService;

    public PasswordlessService(UserRepository users, SocialAccountRepository socialAccounts, PasswordlessClient client,
                               PasswordlessLoginStore loginStore, LoginAttemptService loginAttempts,
                               AuthService authService) {
        this.users = users;
        this.socialAccounts = socialAccounts;
        this.client = client;
        this.loginStore = loginStore;
        this.loginAttempts = loginAttempts;
        this.authService = authService;
    }

    // 승인 결과 확인 상태 (화면에 그대로 보냄)
    public enum LoginStatus {
        PENDING,    // 아직 앱에서 승인하지 않음 → 화면은 계속 확인
        APPROVED,   // 승인 → 로그인 쿠키 발급
        REJECTED,   // 앱에서 거절
        EXPIRED     // 시간 초과, 취소됨, 이미 처리됨, 없는 토큰 (이유를 나누지 않음)
    }

    // 결과 확인 결과: 승인됐을 때만 login(발급한 토큰과 회원)이 채워짐
    public record LoginCheck(LoginStatus status, AuthService.LoginResult login) {
        static LoginCheck of(LoginStatus status) {
            return new LoginCheck(status, null);
        }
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

    // 승인 결과 확인 (화면이 2초마다 호출)
    // 대기 토큰으로 서버에 보관한 세션을 찾아 서빙 API에 결과를 물어봄
    // 서빙 API 호출이 실패하면 대기는 그대로 두고 503/502 → 화면은 다음 확인 때 다시 시도
    public LoginCheck checkLogin(String pendingToken) {
        PendingLogin pending = loginStore.find(pendingToken).orElse(null);
        if (pending == null) {
            return LoginCheck.of(LoginStatus.EXPIRED);
        }

        PasswordlessAuthResult result = client.checkResult(pending.email(), pending.sessionId());
        switch (result) {
            case PENDING:
                return LoginCheck.of(LoginStatus.PENDING);
            case CANCELLED:
                loginStore.remove(pendingToken);
                return LoginCheck.of(LoginStatus.REJECTED);
            case EXPIRED:
                loginStore.remove(pendingToken);
                return LoginCheck.of(LoginStatus.EXPIRED);
            default:
                return approve(pendingToken, pending);
        }
    }

    // 승인(Y): 대기를 꺼내면서 지우고, 일반 로그인과 같은 방식으로 토큰 발급
    private LoginCheck approve(String pendingToken, PendingLogin pending) {
        // 동시에 들어온 다른 확인 요청이 먼저 꺼내 갔으면 여기서는 발급하지 않음 (로그인 토큰은 한 번만)
        if (loginStore.consume(pendingToken).isEmpty()) {
            return LoginCheck.of(LoginStatus.EXPIRED);
        }
        // 기다리는 사이 탈퇴했거나 대상이 아니게 된 회원은 다시 확인해서 막음
        User user = users.findByEmail(pending.email())
                .filter(found -> !found.isDeleted() && !excluded(found))
                .orElseThrow(() -> new UnauthenticatedException(UNAVAILABLE_MESSAGE));
        loginAttempts.reset(user.getEmail()); // 로그인에 성공하면 실패 기록 초기화 (일반 로그인과 같음)
        return new LoginCheck(LoginStatus.APPROVED, authService.issueTokens(user));
    }

    // 승인 대기 취소 (화면의 취소 버튼)
    // 이미 끝났거나 없는 토큰이어도 성공으로 응답 (화면은 결과와 상관없이 대기를 닫으면 됨)
    // 서빙 API 취소가 실패해도 우리 쪽 대기는 이미 지웠으므로 로그만 남김 (나중에 앱에서 승인해도 로그인되지 않음)
    public void cancelLogin(String pendingToken) {
        PendingLogin pending = loginStore.find(pendingToken).orElse(null);
        if (pending == null) {
            return;
        }
        loginStore.remove(pendingToken);
        try {
            client.cancel(pending.email(), pending.sessionId());
        } catch (PasswordlessException e) {
            log.warn("[Passwordless] {} ({})", e.getMessage(), e.getKind());
        }
    }

    // 회원탈퇴 연동: 탈퇴가 DB에 확정된 뒤(커밋 후) 호출
    // 서빙 API에 등록돼 있으면 해제함 (남겨 두면 같은 이메일로 다시 가입했을 때 예전 기기 등록이 이어짐)
    // 실패해도 우리 쪽 탈퇴는 이미 끝났으므로 되돌리지 않고, 나중에 직접 해제할 수 있게 이메일을 로그에 남김
    // (카카오 탈퇴의 연결 끊기 실패 처리와 같은 방식, 자동 재시도는 이후 보완)
    public void unlinkAfterWithdrawal(String email) {
        try {
            if (client.isRegistered(email)) {
                client.withdraw(email);
            }
        } catch (RuntimeException e) {
            // 커밋 후 단계에서 예외가 밖으로 나가면 탈퇴는 성공했는데 화면에는 오류로 보이므로 여기서 모두 잡음
            log.warn("[Passwordless] 탈퇴 회원 등록 해제 실패 (탈퇴는 완료, 이메일={}): {}", email, e.getMessage());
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
