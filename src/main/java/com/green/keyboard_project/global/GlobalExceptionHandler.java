package com.green.keyboard_project.global;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.exceptions.*;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import com.green.keyboard_project.exceptions.InvalidProductImageException;

import java.util.List;

// 전역으로 handler를 처리하기위해 붙이는 어노테이션
@RestControllerAdvice
// 로그를 남기기 위한 어노테이션
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(MissingServletRequestPartException e) {
        return ResponseEntity.badRequest().body(ApiResponse.fail("필수 요청 항목이 누락되었습니다: " + e.getRequestPartName()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResponse.fail("업로드 가능한 최대 이미지 용량(10MB)을 초과했습니다."));
    }

    @ExceptionHandler(InvalidProductImageException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidProductImage(InvalidProductImageException e) {
        return ResponseEntity.badRequest().body(ApiResponse.fail(e.getMessage()));
    }

    // 요청한 데이터가 없을때
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(ResourceNotFoundException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.fail(e.getMessage()));
    }

    // 로그인 정보가 없거나 적절하지 않을때
    // 로그인하지 않은 사용자가 글을 삭제하거나 수정하려할때 등
    @ExceptionHandler (UnauthenticatedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnauthenticated(UnauthenticatedException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.fail(e.getMessage()));
    }

    // 로그인 실패가 너무 많아 잠시 잠겼을 때 (429)
    @ExceptionHandler (TooManyLoginAttemptsException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooManyLoginAttempts(TooManyLoginAttemptsException e) {
        log.warn(e.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(ApiResponse.fail(e.getMessage()));
    }

    // JSON 형식이 깨진 요청은 사용자 입력 오류이므로 400으로 응답
    // (처리기가 없으면 Exception 처리기로 넘어가 500 + 스택트레이스 로그가 남음)
    // 예외 메시지는 기록하지 않아 요청 본문 일부가 로그에 남지 않게 함
    @ExceptionHandler (HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException e) {
        log.warn("요청 본문을 읽을 수 없음");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail("요청 형식을 확인해 주세요."));
    }

    // Validator가 입력 검증 과정에서 에러를 발견했을때
    // 뭐때문에 실패했는지 알려주기위해 resultMessage 출력
    @ExceptionHandler (MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationError(MethodArgumentNotValidException e) {
        // e.getMessage()에는 사용자가 보낸 값(rejected value)이 들어가 비밀번호·이메일이 로그에 남을 수 있음
        // → 어떤 필드가 어떤 규칙에 걸렸는지만 남기고, 입력값과 스택트레이스는 기록하지 않음
        log.warn("입력 검증 실패: {}", e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + "(" + error.getCode() + ")")
                .toList());
        String resultMessage = "";
        List<FieldError> errors = e.getBindingResult().getFieldErrors();
        for (FieldError error : errors) {
            // @AssertTrue는 isXxx() 메서드 이름이 필드명으로 잡혀 내부 이름이 노출되므로 미리 정한 문구만 사용
            String prefix = "AssertTrue".equals(error.getCode()) ? "" : error.getField() + "은(는)";
            resultMessage = resultMessage + prefix + error.getDefaultMessage() + "\n";
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail(resultMessage));
    }

    // 중복때문에 데이터베이스에 저장 실패 시
    @ExceptionHandler (DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataConflict(DataIntegrityViolationException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.fail("중복되거나 저장할 수 없는 데이터입니다."));
    }

    // 누구인지 인증은 되어있지만 해당 작업을 허용하지 않은 경우 (403)
    @ExceptionHandler (AuthorizationFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleForbidden (AuthorizationFailureException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.fail(e.getMessage()));
    }

    // 요청한 작업을 수행하기에 현재 객체의 상태가 올바르지 않을때
    // 앞서 처리된 작업을 또 처리하거나, 순서가 꼬였을때
    @ExceptionHandler (InvalidStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(InvalidStateException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.badRequest()
                .body(ApiResponse.fail(e.getMessage()));
    }

    // 이메일이 사용중이거나 중복일때
    @ExceptionHandler (ResourceConflictException.class)
    public ResponseEntity<ApiResponse<Void>> handleConflict(ResourceConflictException e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.fail(e.getMessage()));
    }

    // 나머지 처리 500으로
    @ExceptionHandler (Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception e) {
        log.error(e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail("서버에서 오류가 발생했습니다."));
    }
}
