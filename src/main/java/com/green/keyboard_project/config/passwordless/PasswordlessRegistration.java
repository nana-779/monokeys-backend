package com.green.keyboard_project.config.passwordless;

// 등록 요청에 성공했을 때 화면에 필요한 값만 담음
public record PasswordlessRegistration(
        String qr,      // 앱으로 찍을 QR 이미지 (data:image/png;base64,...)
        int terms       // QR 유효 시간 (초)
) {
}
