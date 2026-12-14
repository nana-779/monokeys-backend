package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.PasswordChangeRequest;
import com.green.keyboard_project.dto.ProfileUpdateRequest;
import com.green.keyboard_project.dto.SignupRequest;
import com.green.keyboard_project.dto.SignupResponse;
import com.green.keyboard_project.dto.auth.UserResponse;
import com.green.keyboard_project.entity.Address;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.*;
import com.green.keyboard_project.repository.AddressRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.cart.CartItemRepository;
import com.green.keyboard_project.security.WithdrawalAuth;
import com.green.keyboard_project.service.email.EmailVerificationException;
import com.green.keyboard_project.service.email.EmailVerificationService;
import com.green.keyboard_project.service.passwordless.PasswordlessService;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class UserService {
    private final UserRepository users;
    private final AddressRepository addresses;
    private final ObjectProvider<WithdrawalAuth> authentication;
    private final PasswordEncoder passwords;
    private final CartItemRepository cartItemRepository;
    private final EmailVerificationService emailVerification;
    private final LoginAttemptService loginAttempts;
    private final ObjectProvider<PasswordlessService> passwordless;

    // 비밀번호 확인이 잠겼을 때 429 응답에 담을 문구
    public static final String PASSWORD_CONFIRM_LOCKED_MESSAGE =
        "비밀번호 확인 시도가 너무 많습니다. 5분 후 다시 시도해 주세요.";

    @Autowired
    public UserService(UserRepository users, AddressRepository addresses,
                       ObjectProvider<WithdrawalAuth> authentication, PasswordEncoder passwords,
                       CartItemRepository cartItemRepository, EmailVerificationService emailVerification,
                       LoginAttemptService loginAttempts, ObjectProvider<PasswordlessService> passwordless) {
        this.users = users;
        this.addresses = addresses;
        this.authentication = authentication;
        this.passwords = passwords;
        this.cartItemRepository = cartItemRepository;
        this.emailVerification = emailVerification;
        this.loginAttempts = loginAttempts;
        this.passwordless = passwordless;
    }

    // 기존 테스트 코드 호환용 보조 생성자
    public UserService(UserRepository users, AddressRepository addresses,
                       ObjectProvider<WithdrawalAuth> authentication, PasswordEncoder passwords) {
        this(users, addresses, authentication, passwords, null, null, new LoginAttemptService(), null);
    }

    private static LocalDateTime now() { return LocalDateTime.now(ZoneId.of("Asia/Seoul")); }

    // ===== 회원가입 =====

    @Transactional(readOnly = true)
    public boolean isEmailAvailable(String email) { return !users.existsByEmail(email); }

    @Transactional
    public SignupResponse signup(SignupRequest request) {
        // 컨트롤러를 거치지 않아도 가입 증명 확인과 트랜잭션 예약을 먼저 수행합니다.
        if (emailVerification == null) {
            throw new EmailVerificationException(EmailVerificationException.Code.EMAIL_VERIFICATION_UNAVAILABLE);
        }
        emailVerification.reserveForSignup(request.email(), request.verificationToken());
        if (users.existsByEmail(request.email())) { throw duplicateEmail(); }
        LocalDateTime time = now();
        User user = new User();
        user.setEmail(request.email());
        user.setPassword(passwords.encode(request.password()));
        user.setName(request.name());
        user.setPhoneNumber(request.phoneNumber());
        user.setRole(User.RoleType.USER);
        user.setDeleted(false);
        user.setCreatedAt(time);
        user.setUpdatedAt(time);
        try {
            user = users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            if (exception.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode() == 1062) {
                throw duplicateEmail();
            }
            throw exception;
        }
        Address address = new Address();
        address.setUser(user);
        address.setAddressAlias("기본");
        address.setRecipientName(request.name());
        address.setRecipientPhone(request.phoneNumber());
        address.setPostalCode(request.defaultAddress().zonecode());
        address.setRoadAddress(request.defaultAddress().roadAddress());
        address.setDetailAddress(request.defaultAddress().detailAddress());
        address.setDefault(true);
        address.setCreatedAt(time);
        address.setUpdatedAt(time);
        addresses.saveAndFlush(address);
        return new SignupResponse((long) user.getUserId(), user.getEmail(), user.getName(),
                user.getRole().name(), user.isDeleted());
    }

    private static ResourceConflictException duplicateEmail() {
        return new ResourceConflictException("이미 사용 중인 이메일입니다.");
    }

    // ===== 회원탈퇴 =====

    @Transactional(readOnly = true)
    public boolean verifyPassword(int userId, String password) {
        User user = users.findById(userId).orElseThrow(UserService::inactive);
        requirePasswordMember(user);
        return checkCurrentPassword(user, password).matched();
    }

    // 비밀번호 재확인 + 틀린 횟수 안내용: 탈퇴 전 재확인 API가 사용
    @Transactional(readOnly = true)
    public PasswordCheck verifyPasswordWithAttempts(int userId, String password) {
        User user = users.findById(userId).orElseThrow(UserService::inactive);
        requirePasswordMember(user);
        return checkCurrentPassword(user, password);
    }

    // 기존 호출(테스트 등) 호환용: 토큰 없이 부르면 블랙리스트 등록은 건너뜁니다.
    @Transactional
    public void withdraw(int userId, String password) {
        withdraw(userId, password, null);
    }

    // 지금 쓰던 Access Token도 같은 트랜잭션에서 블랙리스트에 등록합니다. 등록이 실패하면 탈퇴 전체가 롤백됩니다.
    @Transactional
    public void withdraw(int userId, String password, String accessToken) {
        User user = users.findByIdForWithdrawal(userId).orElseThrow(UserService::inactive);
        WithdrawalAuth auth = requirePasswordMember(user);
        PasswordCheck check = checkCurrentPassword(user, password);
        if (!check.matched()) {
            throw new AuthorizationFailureException(mismatchMessage("비밀번호가 일치하지 않습니다.", check.failedCount()));
        }
        String email = user.getEmail(); // 탈퇴 처리에서 이메일이 바뀌기 전에 꺼내 둠
        completeWithdrawal(user, auth, accessToken);
        // 패스워드리스 등록 해제 (카카오 회원은 패스워드리스를 등록할 수 없으므로 비밀번호 회원 탈퇴에서만)
        unlinkPasswordlessAfterCommit(email);
    }

    // 탈퇴가 DB에 확정된 뒤(커밋 후)에만 서빙 API 해제를 요청
    // 탈퇴가 롤백되면 요청하지 않음 (해제했는데 탈퇴는 안 된 상태가 되지 않게)
    private void unlinkPasswordlessAfterCommit(String email) {
        PasswordlessService service = passwordless == null ? null : passwordless.getIfAvailable();
        if (service == null) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    service.unlinkAfterWithdrawal(email);
                }
            });
        } else {
            service.unlinkAfterWithdrawal(email);
        }
    }

    // 비밀번호가 없는 회원(카카오 등 소셜 회원) 탈퇴: 비밀번호 대신 안내 동의를 받고 탈퇴합니다. (AUTH-007)
    // 비밀번호 회원이 이 경로로 비밀번호 확인 없이 탈퇴하지 못하도록 막습니다.
    @Transactional
    public void withdrawWithoutPassword(int userId, String accessToken) {
        User user = users.findByIdForWithdrawal(userId).orElseThrow(UserService::inactive);
        if (user.isDeleted()) { throw inactive(); }
        WithdrawalAuth auth = authentication.getIfAvailable();
        if (auth == null) { throw new InvalidStateException("회원 인증 연동을 사용할 수 없습니다."); }
        if (auth.isPasswordMember(userId)) {
            throw new AuthorizationFailureException("비밀번호를 확인한 뒤 탈퇴해 주세요.");
        }
        completeWithdrawal(user, auth, accessToken);
    }

    // 탈퇴 공통 처리: 본인 확인을 마친 회원의 개인정보를 지우고, 토큰을 무효화하고, 장바구니를 비웁니다.
    // 일반 회원(비밀번호 확인)과 소셜 회원(안내 동의) 탈퇴가 같이 사용합니다. 본인 확인은 호출하는 쪽에서 끝내야 합니다.
    private void completeWithdrawal(User user, WithdrawalAuth auth, String accessToken) {
        // 32자리 무작위 식별자와 도메인을 합쳐 users.email의 50자 한도를 지킵니다.
        user.setEmail("w-" + UUID.randomUUID().toString().replace("-", "") + "@account.invalid");
        user.setPassword(passwords.encode(UUID.randomUUID().toString()));
        user.setName("탈퇴 회원");
        user.setPhoneNumber(null);
        user.setDeleted(true);
        user.setDeletedAt(now());
        user.setUpdatedAt(user.getDeletedAt());
        auth.revokeRefreshTokens(user.getUserId());
        auth.blacklistAccessToken(accessToken);

        if (cartItemRepository != null) {
            cartItemRepository.deleteByUser(user);
        }
    }

    // 회원정보 수정: 회원 이름·전화번호와 기본 배송지(주소·수령인)를 한 트랜잭션에서 함께 바꿉니다.
    // 회원가입이 회원 이름·전화번호를 기본 배송지 수령인으로 저장하므로 수정할 때도 같이 맞춥니다.
    @Transactional
    public UserResponse updateProfile(int userId, ProfileUpdateRequest request) {
        User user = users.findById(userId).orElseThrow(UserService::inactive);
        if (user.isDeleted()) { throw inactive(); }
        Address address = addresses.findByUser_UserIdAndIsDefaultTrue(userId).orElse(null);

        // 우리 서비스는 회원 주소를 별도로 두지 않고 address 테이블의 기본 배송지(is_default)로 통합 관리합니다.
        // 카카오 회원은 가입 시 주소를 받지 않아 기본 배송지 데이터가 없으므로,
        // 회원정보 수정에서 처음 주소를 입력·저장할 때 기본 배송지로 새로 등록합니다. (AUTH-007, 이전엔 404)
        if (address == null) {
            LocalDateTime time = now();
            user.setName(request.name());
            user.setPhoneNumber(request.phoneNumber());
            user.setUpdatedAt(time);
            address = new Address();
            address.setUser(user);
            address.setAddressAlias("기본");
            address.setRecipientName(request.name());
            address.setRecipientPhone(request.phoneNumber());
            address.setPostalCode(request.postalCode());
            address.setRoadAddress(request.address());
            address.setDetailAddress(request.detailAddress());
            address.setDefault(true);
            address.setCreatedAt(time);
            address.setUpdatedAt(time);
            addresses.saveAndFlush(address);
            return UserResponse.from(user, address);
        }

        // 바뀐 값이 없으면 저장하지 않고 수정 일시도 그대로 둡니다.
        boolean changed = !Objects.equals(request.name(), user.getName())
            || !Objects.equals(request.phoneNumber(), user.getPhoneNumber())
            || !Objects.equals(request.name(), address.getRecipientName())
            || !Objects.equals(request.phoneNumber(), address.getRecipientPhone())
            || !Objects.equals(request.postalCode(), address.getPostalCode())
            || !Objects.equals(request.address(), address.getRoadAddress())
            || !Objects.equals(request.detailAddress(), address.getDetailAddress());
        if (changed) {
            user.setName(request.name());
            user.setPhoneNumber(request.phoneNumber());
            user.setUpdatedAt(now());
            address.setRecipientName(request.name());
            address.setRecipientPhone(request.phoneNumber());
            address.setPostalCode(request.postalCode());
            address.setRoadAddress(request.address());
            address.setDetailAddress(request.detailAddress());
        }
        return UserResponse.from(user, address);
    }

    // 비밀번호 변경: 현재 비밀번호를 확인한 뒤 바꾸고, Refresh Token을 지워 새 비밀번호로 다시 로그인하게 합니다.
    // 탈퇴와 같은 본인 확인(requirePasswordMember)과 토큰 삭제(revokeRefreshTokens)를 재사용합니다.
    // 지금 쓰던 Access Token도 같은 트랜잭션에서 블랙리스트에 등록합니다. 등록이 실패하면 비밀번호 변경 전체가 롤백됩니다.
    @Transactional
    public void changePassword(int userId, PasswordChangeRequest request, String accessToken) {
        User user = users.findById(userId).orElseThrow(UserService::inactive);
        WithdrawalAuth auth = requirePasswordMember(user);
        PasswordCheck check = checkCurrentPassword(user, request.currentPassword());
        if (!check.matched()) {
            throw new AuthorizationFailureException(mismatchMessage("현재 비밀번호가 일치하지 않습니다.", check.failedCount()));
        }
        user.setPassword(passwords.encode(request.newPassword()));
        user.setUpdatedAt(now());
        auth.revokeRefreshTokens(userId);
        auth.blacklistAccessToken(accessToken);
    }

    // 로그인한 상태에서 현재 비밀번호를 확인하는 세 곳(탈퇴 전 재확인·탈퇴·비밀번호 변경)이 같이 쓰는 확인 메서드
    // 세션을 훔친 사람이 비밀번호를 계속 넣어 보며 맞히지 못하게, 로그인과 같은 실패 횟수 제한을 적용합니다.
    // - 세 곳이 회원 번호 하나로 횟수를 같이 셈 (기능을 바꿔 가며 5번씩 시도하는 것 방지)
    // - 15분 안에 5번 틀리면 5분 동안 세 곳 모두 429, 잠겨 있으면 BCrypt 비교 전에 바로 거절
    // - BCrypt 비교 전에 실패 1회를 미리 기록하고, 맞히면 실패 기록 초기화
    //   (비교 후에 기록하면 동시에 보낸 요청들이 모두 잠금 확인을 통과해 5번 넘게 시도할 수 있음)
    private PasswordCheck checkCurrentPassword(User user, String rawPassword) {
        String key = passwordConfirmKey(user.getUserId());
        int attempts = loginAttempts.tryAttempt(key, PASSWORD_CONFIRM_LOCKED_MESSAGE);
        boolean matched = passwords.matches(rawPassword, user.getPassword());
        if (matched) {
            loginAttempts.reset(key);
            return new PasswordCheck(true, 0);
        }
        return new PasswordCheck(false, attempts);
    }

    // 비밀번호 확인 결과: 일치 여부와, 틀린 경우 지금까지 틀린 누적 횟수
    public record PasswordCheck(boolean matched, int failedCount) {
        public int maxAttempts() { return LoginAttemptService.MAX_FAILURES; }
        public int remainingAttempts() { return Math.max(0, maxAttempts() - failedCount); }
    }

    // 틀렸을 때 안내 문구: 틀린 횟수와 남은 횟수(다 틀리면 잠금 안내)
    static String mismatchMessage(String base, int failedCount) {
        int max = LoginAttemptService.MAX_FAILURES;
        if (failedCount >= max) {
            return base + " (" + failedCount + "/" + max + "회 실패, 5분 후 다시 시도해 주세요.)";
        }
        return base + " (" + failedCount + "/" + max + "회 실패, 남은 시도 " + (max - failedCount) + "회)";
    }

    // 실패 횟수를 셀 때 쓰는 키. 로그인 기록은 이메일(항상 '@' 포함)을 키로 쓰므로 '@'가 없는 이 키와 겹치지 않음
    static String passwordConfirmKey(int userId) {
        return "password-confirm:" + userId;
    }

    private WithdrawalAuth requirePasswordMember(User user) {
        if (user.isDeleted()) { throw inactive(); }
        WithdrawalAuth auth = authentication.getIfAvailable();
        if (auth == null) { throw new InvalidStateException("회원 인증 연동을 사용할 수 없습니다."); }
        if (!auth.isPasswordMember(user.getUserId())) {
            throw new AuthorizationFailureException("계정에 등록된 인증 수단으로 본인을 확인해 주세요.");
        }
        return auth;
    }

    private static UnauthenticatedException inactive() {
        return new UnauthenticatedException("로그인 정보를 다시 확인해 주세요.");
    }
}
