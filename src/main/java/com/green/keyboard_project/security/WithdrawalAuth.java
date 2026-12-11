package com.green.keyboard_project.security;

/** 로그인 인증 계층과 회원탈퇴를 연결하는 계약. JwtWithdrawalAuth가 AuthService에 위임합니다. */
public interface WithdrawalAuth {
    record Principal(int userId) { }
    boolean isPasswordMember(int userId);
    /** 회원 탈퇴 트랜잭션 안에서 모든 Refresh Token을 무효화해야 합니다. */
    void revokeRefreshTokens(int userId);
    /** 탈퇴·비밀번호 변경 트랜잭션 안에서 현재 Access Token을 블랙리스트에 등록해야 합니다. 실패하면 예외를 던져 전체를 롤백합니다. */
    void blacklistAccessToken(String accessToken);
}