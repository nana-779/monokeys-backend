package com.green.keyboard_project.config.passwordless;

import org.springframework.boot.context.properties.ConfigurationProperties;

// application.properties의 passwordless.* 설정값(환경변수로 주입)을 한곳에 모아 둠
// 서빙 API 주소가 없는 팀원도 서버는 켜져야 하므로 필수 확인(@NotBlank)은 걸지 않고,
// 실제로 패스워드리스를 쓸 때 비어 있는지 확인함
@ConfigurationProperties(prefix = "passwordless")
public record PasswordlessProperties(
        String apiBaseUrl   // 서빙 API 주소 (로컬: 외부 IP, 배포: AWS 내부 IP)
) {
    // 서빙 API를 호출할 수 있는 설정인지
    public boolean isConfigured() {
        return apiBaseUrl != null && !apiBaseUrl.isBlank();
    }
}
