package com.green.keyboard_project.config.passwordless;

// 로그인 승인 결과
public enum PasswordlessAuthResult {
    APPROVED,   // auth == "Y" : 앱에서 승인함 (이 경우에만 로그인 성공)
    PENDING,    // auth == "W" 등 : 아직 승인 대기 중
    CANCELLED,  // auth == "C" : 취소됨
    EXPIRED     // result false + code 000.1 : 유효 시간이 지남
}
