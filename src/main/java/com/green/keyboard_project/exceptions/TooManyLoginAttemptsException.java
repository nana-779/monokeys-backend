package com.green.keyboard_project.exceptions;

// 로그인 실패가 너무 많아 잠시 잠긴 경우 (429)
public class TooManyLoginAttemptsException extends RuntimeException {
    public TooManyLoginAttemptsException(String message) {
        super(message);
    }
}
