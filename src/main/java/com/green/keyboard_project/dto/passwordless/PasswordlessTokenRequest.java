package com.green.keyboard_project.dto.passwordless;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 승인 결과 확인·취소 요청 (로그인 요청 때 받은 대기 토큰)
// 우리 서버가 만드는 대기 토큰은 43자라, 지나치게 긴 값은 서비스에 들어가기 전에 400으로 거절
public record PasswordlessTokenRequest(
        @NotBlank @Size(max = 64) String pendingToken
) {
    // 로그에 대기 토큰이 그대로 찍히지 않게 함
    @Override
    public String toString() {
        return "PasswordlessTokenRequest[redacted]";
    }
}
