package com.green.keyboard_project.config.passwordless;

// 로그인 요청(login-trigger)에 성공했을 때 받은 값
// sessionId는 결과 확인용 열쇠라 화면에 보내지 않고 서버에만 보관함
public record PasswordlessLoginTicket(
        String sessionId,        // 결과 확인·취소할 때 쓰는 세션 ID
        int term,                // 승인 유효 시간 (초)
        String servicePassword   // 화면에 보여 주고 앱의 번호와 맞춰 보게 하는 인증번호
) {
    // 로그에 세션 ID가 그대로 찍히지 않게 함
    @Override
    public String toString() {
        return "PasswordlessLoginTicket[redacted]";
    }
}
