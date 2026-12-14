package com.green.keyboard_project.dto.passwordless;

import com.green.keyboard_project.dto.auth.UserResponse;

// 승인 결과 확인 응답
// status: PENDING(대기 중) / APPROVED(승인, 로그인 쿠키 발급) / REJECTED(앱에서 거절) / EXPIRED(시간 초과·취소·없는 토큰)
// user: 승인됐을 때만 채움 (일반 로그인 응답의 data.user와 같은 형식)
public record PasswordlessLoginResultResponse(
        String status,
        UserResponse user
) {
}
