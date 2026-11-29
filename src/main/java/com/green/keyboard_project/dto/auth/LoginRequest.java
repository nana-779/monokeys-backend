package com.green.keyboard_project.dto.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 로그인 요청 데이터 (서버에서도 필수값·이메일 형식 재검증)
// 이메일은 회원가입·DB와 같은 50자 제한 (지나치게 긴 값으로 서버 메모리를 쓰지 못하게)
public record LoginRequest(
        @NotBlank @Email @Size(max = 50) String email,
        @NotBlank String password
) {
}
