package com.green.keyboard_project.dto.passwordless;

// 패스워드리스 등록 여부 (등록 화면 표시, QR 등록 완료 확인 폴링에 사용)
public record PasswordlessStatusResponse(
        boolean registered
) {
}
