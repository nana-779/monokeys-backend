package com.green.keyboard_project.exceptions;

import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.sql.SQLException;

public final class PaymentLockFailure {
    public static final String RETRY_MESSAGE = "다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.";
    public static final String CHECK_MESSAGE = "결제 결과를 확인해야 합니다. 다시 결제하지 말고 주문 내역을 확인해 주세요.";

    private PaymentLockFailure() {}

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
