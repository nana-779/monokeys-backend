package com.green.keyboard_project.dto;

/** 현재 비밀번호가 확인되었는지와, 틀린 경우 누적 실패 횟수·남은 시도 횟수를 전달합니다. */
public record WithdrawalPasswordResponse(boolean verified, int failedCount, int remainingAttempts, int maxAttempts) {
}
