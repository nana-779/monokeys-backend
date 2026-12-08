package com.green.keyboard_project.dto.auth;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;

// 로그인 요청 데이터 (서버에서도 필수값·이메일 형식 재검증)
// 이메일은 회원가입·DB와 같은 50자 제한 (지나치게 긴 값으로 서버 메모리를 쓰지 못하게)
public record LoginRequest(
        @NotBlank @Email @Size(max = 50) String email,
        @NotBlank String password
) {
    // BCrypt는 72바이트까지만 처리하므로, 초과 값은 서비스에 들어가기 전에 400으로 거절함
    // (초과 시 BCrypt 예외로 500이 나고 로그인 실패 횟수도 기록되지 않던 문제 방지)
    @AssertTrue(message = "비밀번호 길이를 확인해 주세요.")
    public boolean isPasswordLengthValid() {
        return password == null || password.isBlank()
                || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    // record 기본 toString은 비밀번호를 그대로 출력하므로, 로그에 찍혀도 값이 보이지 않게 가림
    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
