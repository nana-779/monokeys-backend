package com.green.keyboard_project.config.kakao;

// 카카오에서 받아 온 회원 정보 중 우리 서비스에 필요한 것만 담음
public record KakaoUser(
        String id,              // 카카오 회원번호 (social_account.provider_user_id에 저장)
        String email,           // 카카오 계정 이메일 (필수 동의)
        boolean emailVerified,  // 카카오가 인증을 마친 유효한 이메일인지 (is_email_valid && is_email_verified)
        String nickname         // 닉네임 (users.name에 저장)
) {
}
