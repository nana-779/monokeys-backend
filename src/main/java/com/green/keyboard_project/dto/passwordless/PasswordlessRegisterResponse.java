package com.green.keyboard_project.dto.passwordless;

// 패스워드리스 등록 QR (앱으로 찍어 등록)
// QR을 찍지 못할 때는 앱의 "등록정보 직접 입력"에 서버 URL과 등록 코드를 넣어 등록
public record PasswordlessRegisterResponse(
        String qr,          // QR 이미지 (data:image/png;base64,...)
        int expiresIn,      // QR 유효 시간 (초)
        String serverUrl,   // 직접 입력용 서버 URL
        String registerKey  // 직접 입력용 등록 코드
) {
    // 로그에 등록 코드가 그대로 찍히지 않게 함
    @Override
    public String toString() {
        return "PasswordlessRegisterResponse[redacted]";
    }
}
