package com.green.keyboard_project.dto.passwordless;

// 패스워드리스 로그인 요청 결과 (앱에서 승인할 때까지 화면이 들고 있는 값)
public record PasswordlessLoginResponse(
        String pendingToken,     // 승인 결과 확인·취소할 때 보내는 대기 토큰 (서빙 API 세션 ID가 아닌 우리 서버가 만든 랜덤 값)
        String servicePassword,  // 화면에 보여 주고 앱의 번호와 맞춰 보게 하는 인증번호
        long expiresIn           // 승인 대기 시간 (초)
) {
    // 로그에 대기 토큰이 그대로 찍히지 않게 함
    @Override
    public String toString() {
        return "PasswordlessLoginResponse[redacted]";
    }
}
