package com.green.keyboard_project.config.kakao;

import org.springframework.boot.context.properties.ConfigurationProperties;

// application.properties의 kakao.* 설정값(환경변수로 주입)을 한곳에 모아 둠
// 키가 없는 팀원도 서버는 켜져야 하므로 필수 확인(@NotBlank)은 걸지 않고,
// 실제로 카카오 로그인을 쓸 때 비어 있는지 확인함
@ConfigurationProperties(prefix = "kakao")
public record KakaoProperties(
        String clientId,      // REST API 키
        String clientSecret,  // 클라이언트 시크릿
        String redirectUri,   // 카카오가 code를 보내 줄 백엔드 주소
        String adminKey       // 탈퇴 시 연결 끊기용 어드민 키
) {
    // 로그인에 필요한 값이 모두 있는지
    public boolean isLoginConfigured() {
        return hasText(clientId) && hasText(clientSecret) && hasText(redirectUri);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
