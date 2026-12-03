package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.Supplier;

@Component
public class WishlistRegistrationLocks {
    private final EntityManager entityManager;

    public WishlistRegistrationLocks(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    record ProductState(boolean active, boolean deleted, String categoryId) {}

    public <T> T withWaitLimits(Supplier<T> operation) {
        // 첫 조회부터 삽입까지 같은 연결의 행 잠금과 메타데이터 잠금 대기를 제한한다.
        return entityManager.unwrap(Session.class).doReturningWork(connection -> {
            try (Statement statement = connection.createStatement()) {
                int rowWait;
                int metadataWait;
                try (var result = statement.executeQuery(
                        "SELECT @@session.innodb_lock_wait_timeout, @@session.lock_wait_timeout")) {
                    if (!result.next()) throw new SQLException("찜 등록의 잠금 대기 설정을 읽지 못했습니다.");
                    rowWait = result.getInt(1);
                    metadataWait = result.getInt(2);
                }
                try {
                    setWaitLimits(statement, 1, 1);
                    return operation.get();
                } finally {
                    // 풀에 반환되기 전에 원래 값으로 복구한다. 복구 실패 시 연결 재사용을 막는다.
                    restoreWaitLimits(connection, statement, rowWait, metadataWait);
                }
            }
        });
    }

    ProductState lockParents(int userId, int productId) {
        return entityManager.unwrap(Session.class).doReturningWork(connection -> {
            lockActiveMember(connection, userId);
            return lockProduct(connection, productId);
        });
    }

    private static void lockActiveMember(Connection connection, int userId) throws SQLException {
        try (var query = connection.prepareStatement(
                "SELECT is_deleted FROM users WHERE user_id = ? FOR SHARE NOWAIT")) {
            query.setInt(1, userId);
            try (var result = query.executeQuery()) {
                if (!result.next() || result.getBoolean(1)) {
                    throw new UnauthenticatedException(AuthService.LOGIN_REQUIRED);
                }
            }
        }
    }

    private static ProductState lockProduct(Connection connection, int productId) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT is_active, is_deleted, category_id FROM product
                WHERE product_id = ? FOR SHARE NOWAIT
                """)) {
            query.setInt(1, productId);
            try (var result = query.executeQuery()) {
                if (!result.next()) throw new ResourceNotFoundException("상품을 찾을 수 없습니다.");
                return new ProductState(result.getBoolean(1), result.getBoolean(2), result.getString(3));
            }
        }
    }

    private static void setWaitLimits(Statement statement, int rowWait, int metadataWait) throws SQLException {
        statement.execute("SET SESSION innodb_lock_wait_timeout = " + rowWait
                + ", SESSION lock_wait_timeout = " + metadataWait);
    }

    private static void restoreWaitLimits(Connection connection, Statement statement, int rowWait,
                                          int metadataWait) throws SQLException {
        try {
            setWaitLimits(statement, rowWait, metadataWait);
        } catch (SQLException failure) {
            try {
                connection.abort(Runnable::run);
            } catch (SQLException abortFailure) {
                failure.addSuppressed(abortFailure);
            }
            throw failure;
        }
    }
}
