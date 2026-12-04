package com.green.keyboard_project.config.kakao;

// 카카오와 통신하다 실패했을 때 (code 만료, 키 오류, 카카오 서버 응답 없음 등)
// 실패 이유는 서버 로그로만 남기고, 사용자에게는 "카카오 로그인 실패"로만 안내함
public class KakaoLoginException extends RuntimeException {
    public KakaoLoginException(String message) {
        super(message);
    }
}
