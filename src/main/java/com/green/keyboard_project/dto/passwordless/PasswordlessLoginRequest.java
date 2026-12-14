package com.green.keyboard_project.dto.passwordless;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 패스워드리스 로그인 요청 (비밀번호 없이 이메일만 입력)
// 이메일 검사는 일반 로그인(LoginRequest)과 같게 맞춤
public record PasswordlessLoginRequest(
        @NotBlank @Email @Size(max = 50) String email
) {
}
