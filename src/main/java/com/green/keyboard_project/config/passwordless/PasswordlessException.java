package com.green.keyboard_project.config.passwordless;

// 서빙 API 호출이 실패했을 때
// 자세한 이유(message)는 서버 로그로만 남기고, 화면 안내 문구는 종류(kind)로 고름
public class PasswordlessException extends RuntimeException {

    public enum Kind {
        UNAVAILABLE,  // 주소 없음, 연결 실패, 시간 초과 → "잠시 후 다시 시도해 주세요."
        FAILED        // 서빙 API가 실패로 응답함, 응답 형식 오류 → 일반 오류 안내
    }

    private final Kind kind;

    public PasswordlessException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }
}
