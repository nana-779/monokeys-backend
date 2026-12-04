package com.green.keyboard_project.service;

import com.green.keyboard_project.config.kakao.KakaoLoginException;
import com.green.keyboard_project.config.kakao.KakaoUser;
import com.green.keyboard_project.entity.SocialAccount;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

// AUTH-007 카카오 로그인: 카카오 회원 정보로 우리 회원을 찾거나 새로 가입시킨 뒤 토큰 발급
@Service
@RequiredArgsConstructor
public class KakaoAuthService {

    private static final int EMAIL_MAX_LENGTH = 50;   // users.email 길이
    private static final int NAME_MAX_LENGTH = 50;    // users.name 길이
    private static final String DEFAULT_NAME = "카카오 회원";

    private final SocialAccountRepository socialAccountRepository;
    private final UserRepository userRepository;
    private final AuthService authService;
    private final UserService userService;

    @Transactional
    public AuthService.LoginResult login(KakaoUser kakaoUser) {
        // 1) 이미 카카오로 가입한 회원이면 바로 로그인
        Optional<SocialAccount> linked = socialAccountRepository
                .findByProviderAndProviderUserId(SocialAccount.Provider.KAKAO, kakaoUser.id());
        if (linked.isPresent()) {
            User user = linked.get().getUser();
            if (!user.isDeleted()) {
                return authService.issueTokens(user);
            }
            // 탈퇴 회원에게 연결 정보가 남아 있으면(탈퇴 시 삭제하지만 혹시 남은 경우) 지우고 새 회원으로 가입
            socialAccountRepository.delete(linked.get());
            socialAccountRepository.flush();
        }

        // 2) 처음 로그인하는 카카오 계정이면 새로 가입
        return authService.issueTokens(signup(kakaoUser));
    }

    // 카카오 회원 탈퇴: 우리 쪽 탈퇴 처리와 카카오 연결 정보 삭제를 한 트랜잭션으로 처리
    // 반환값: 카카오 연결 끊기 요청에 쓸 카카오 회원번호 (연결 정보가 없으면 빈 값)
    // 카카오 연결 끊기는 외부 요청이라 이 트랜잭션이 끝난 뒤 컨트롤러에서 따로 요청함
    @Transactional
    public Optional<String> withdraw(int userId, String accessToken) {
        // 연결 정보를 지우기 전에 카카오 회원번호를 먼저 꺼내 둠
        Optional<String> kakaoUserId = socialAccountRepository
                .findByUser_UserIdAndProvider(userId, SocialAccount.Provider.KAKAO)
                .map(SocialAccount::getProviderUserId);

        // 비밀번호 회원이면 여기서 거절되고 아래 삭제까지 모두 취소됨
        userService.withdrawWithoutPassword(userId, accessToken);

        // 회원(users)은 논리삭제지만 카카오 연결 정보는 직접 삭제
        // - 카카오 회원번호 중복 방지 제약 때문에, 남겨 두면 같은 카카오 계정으로 재가입이 막히거나 탈퇴 회원에 연결됨
        // - 카카오 회원번호도 개인정보라 탈퇴 시 지움
        // - 회원 행이 남아 있어 DB의 ON DELETE CASCADE가 동작하지 않으므로 직접 삭제
        socialAccountRepository.deleteByUser_UserId(userId);
        return kakaoUserId;
    }

    private User signup(KakaoUser kakaoUser) {
        String email = kakaoUser.email();
        // 이메일은 필수 동의라 보통 있지만, 없거나 너무 길면 users 테이블에 저장할 수 없음
        if (email == null || email.isBlank() || email.length() > EMAIL_MAX_LENGTH) {
            throw new KakaoLoginException("카카오 이메일 없음 또는 길이 초과");
        }
        // 인증되지 않았거나 유효하지 않은 이메일은 저장하지 않음
        // (남의 이메일을 먼저 차지해 실제 주인의 이메일 가입을 막는 이메일 선점 방지)
        // 이미 가입한 카카오 회원은 회원번호로 찾으므로 재로그인에는 영향 없음
        if (!kakaoUser.emailVerified()) {
            throw new KakaoLoginException("카카오 이메일 미인증 또는 유효하지 않음");
        }
        // 같은 이메일로 일반 가입한 회원이 있으면 막음 (자동 연결은 남의 이메일로 계정을 가로챌 위험이 있어 하지 않음)
        // 탈퇴 회원은 이메일이 바뀌어 있어서 여기에 걸리지 않음
        if (userRepository.existsByEmail(email)) {
            throw new KakaoLoginException(KakaoLoginException.EMAIL_EXISTS, "같은 이메일로 가입한 회원 있음");
        }

        LocalDateTime now = LocalDateTime.now();
        User user = new User();
        user.setEmail(email);
        user.setPassword(null);                 // 카카오 회원은 비밀번호 없음
        user.setName(toName(kakaoUser.nickname()));
        user.setPhoneNumber(null);
        user.setRole(User.RoleType.USER);
        user.setDeleted(false);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);

        SocialAccount social = new SocialAccount();
        social.setUser(user);
        social.setProvider(SocialAccount.Provider.KAKAO);
        social.setProviderUserId(kakaoUser.id());
        social.setCreatedAt(now);

        try {
            userRepository.saveAndFlush(user);
            socialAccountRepository.saveAndFlush(social);
        } catch (DataIntegrityViolationException e) {
            // 같은 카카오 계정·이메일로 동시에 가입 요청이 들어와 DB 유니크 제약에 걸린 경우
            // 회원·연결 정보 저장은 함께 취소됨 (같은 트랜잭션)
            throw new KakaoLoginException("카카오 회원 저장 실패 (중복)");
        }
        return user;
    }

    // 닉네임을 회원 이름으로 사용 (없으면 기본 이름, 길면 users.name 길이에 맞게 자름)
    private static String toName(String nickname) {
        if (nickname == null || nickname.isBlank()) return DEFAULT_NAME;
        String name = nickname.strip();
        return name.length() > NAME_MAX_LENGTH ? name.substring(0, NAME_MAX_LENGTH) : name;
    }
}
