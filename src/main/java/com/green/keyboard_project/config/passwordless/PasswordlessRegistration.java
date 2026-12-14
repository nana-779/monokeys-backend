package com.green.keyboard_project.config.passwordless;

// 등록 요청에 성공했을 때 화면에 필요한 값만 담음
// QR을 앱으로 찍지 못할 때 앱의 "등록정보 직접 입력"에 쓸 서버 URL과 등록 코드도 함께 담음 (강의자료 등록 화면과 같음)
public record PasswordlessRegistration(
        String qr,          // 앱으로 찍을 QR 이미지 (data:image/png;base64,...)
        int terms,          // QR 유효 시간 (초)
        String serverUrl,   // 앱이 접속할 인증서버 주소 (직접 입력용)
        String registerKey  // 등록 코드 (직접 입력용, 유효 시간 동안만 사용 가능)
) {
    // 로그에 등록 코드가 그대로 찍히지 않게 함
    @Override
    public String toString() {
        return "PasswordlessRegistration[redacted]";
    }
}
