package com.green.keyboard_project.dto.passwordless;

// 패스워드리스 등록 QR (앱으로 찍어 등록)
public record PasswordlessRegisterResponse(
        String qr,          // QR 이미지 (data:image/png;base64,...)
        int expiresIn       // QR 유효 시간 (초)
) {
}
