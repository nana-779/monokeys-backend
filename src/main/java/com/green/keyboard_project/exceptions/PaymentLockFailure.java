package com.green.keyboard_project.exceptions;

import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.sql.SQLException;

/** JPA와 DB 드라이버가 다르게 전달하는 데드락 및 잠금 대기 오류를 판별합니다. */
public final class PaymentLockFailure {
    public static final String RETRY_MESSAGE = "다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.";
    public static final String CHECK_MESSAGE = "결제 결과를 확인해야 합니다. 다시 결제하지 말고 주문 내역을 확인해 주세요.";

    private PaymentLockFailure() {}

    /** PG 승인 요청을 보내기 전에 잠금에 실패한 경우입니다. */
    public static final class BeforeApproval extends ResourceConflictException {
        public BeforeApproval() {
            super(RETRY_MESSAGE);
        }
    }

    // 트랜잭션 커밋에서 감싼 예외도 원인까지 따라가 검사합니다.
    public static boolean matches(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PessimisticLockingFailureException || cause instanceof PessimisticLockException
                    || cause instanceof LockTimeoutException) return true;
            if (cause instanceof SQLException sql && ("40001".equals(sql.getSQLState())
                    || sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213 || sql.getErrorCode() == 50200)) {
                return true;
            }
        }
        return false;
    }
}
