package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.exceptions.TooManyRequestsException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// 서빙 API 호출 실패를 화면 안내 문구로 바꿈
// 자세한 이유는 서버 로그에만 남기고 화면에는 정해진 문구만 보냄
// (GlobalExceptionHandler의 Exception 처리보다 먼저 잡도록 우선순위를 높임)
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = PasswordlessController.class)
public class PasswordlessExceptionHandler {

    static final String UNAVAILABLE_MESSAGE = "잠시 후 다시 시도해 주세요.";
    static final String FAILED_MESSAGE = "패스워드리스 처리 중 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.";

    @ExceptionHandler(PasswordlessException.class)
    public ResponseEntity<ApiResponse<Void>> passwordlessFailure(PasswordlessException error) {
        log.warn("[Passwordless] {} ({})", error.getMessage(), error.getKind());
        boolean unavailable = error.getKind() == PasswordlessException.Kind.UNAVAILABLE;
        return ResponseEntity.status(unavailable ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY)
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.fail(unavailable ? UNAVAILABLE_MESSAGE : FAILED_MESSAGE));
    }

    // 같은 이메일로 너무 빨리 다시 로그인 요청했을 때: 429 + 다시 시도할 수 있을 때까지 남은 초(Retry-After)
    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ApiResponse<Void>> tooManyRequests(TooManyRequestsException error) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(error.getRetryAfterSeconds()))
                .body(ApiResponse.fail(error.getMessage()));
    }
}
