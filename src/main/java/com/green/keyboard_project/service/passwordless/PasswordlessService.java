package com.green.keyboard_project.service.passwordless;

import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessRegistration;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.AuthService;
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

    public PasswordlessService(UserRepository users, SocialAccountRepository socialAccounts, PasswordlessClient client) {
        this.users = users;
        this.socialAccounts = socialAccounts;
        this.client = client;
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

    // 패스워드리스를 쓸 수 있는 회원인지 확인하고 이메일을 돌려줌
    // - 탈퇴 회원: 로그인 정보 오류 (401)
    // - 카카오 회원: 우리 사이트 비밀번호가 없어 본인 확인을 할 수 없으므로 사용 불가 (403, 통일 문구)
    // - 관리자: 패스워드리스 대상이 아님 (403, 통일 문구)
    private String eligibleEmail(int userId) {
        User user = users.findById(userId)
                .filter(found -> !found.isDeleted())
                .orElseThrow(() -> new UnauthenticatedException("로그인 정보를 다시 확인해 주세요."));
        // 관리자는 등록한 기기가 없으면 로그인할 수 없게 되므로 패스워드리스를 쓰지 않음
        if (user.getRole() == User.RoleType.ADMIN || socialAccounts.existsByUser_UserId(userId)) {
            throw new AuthorizationFailureException(UNAVAILABLE_MESSAGE);
        }
        return user.getEmail();
    }
}
