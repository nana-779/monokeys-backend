package com.green.keyboard_project.exceptions;

// 요청이 너무 많아 잠시 막힌 경우 (429)
// - 다시 시도할 수 있을 때까지 남은 시간(초)을 함께 담아, 응답의 Retry-After 헤더로 알려 줌
public class TooManyRequestsException extends RuntimeException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(String message, long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
