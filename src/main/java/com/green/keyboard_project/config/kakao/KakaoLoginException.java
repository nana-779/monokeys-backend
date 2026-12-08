package com.green.keyboard_project.config.kakao;

// 카카오 로그인이 실패했을 때 (code 만료, 키 오류, 카카오 서버 응답 없음, 같은 이메일 회원 있음 등)
// 자세한 이유(message)는 서버 로그로만 남기고, 프론트에는 오류 코드(errorCode)만 넘겨 안내 문구를 고르게 함
public class KakaoLoginException extends RuntimeException {

    // 프론트로 보내는 오류 코드 (주소의 login_error 값)
    public static final String FAILED = "kakao_failed";          // 카카오 로그인 실패 (다시 시도 안내)
    public static final String EMAIL_EXISTS = "email_exists";    // 같은 이메일로 일반 가입한 회원이 있음

    private final String errorCode;

    public KakaoLoginException(String message) {
        this(FAILED, message);
    }

    public KakaoLoginException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
