package com.green.keyboard_project.dto;

import jakarta.validation.constraints.AssertTrue;

/** 소셜 회원 탈퇴 요청: 비밀번호 대신 탈퇴 안내에 동의했는지 받습니다. (AUTH-007) */
public record SocialWithdrawalRequest(
        @AssertTrue(message = "탈퇴 안내에 동의해 주세요.") boolean agreed) {
}
