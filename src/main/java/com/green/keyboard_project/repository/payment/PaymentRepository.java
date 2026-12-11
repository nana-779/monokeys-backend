package com.green.keyboard_project.repository.payment;

import com.green.keyboard_project.entity.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Integer> {
    // 주문에 연결된 결제 한 건을 사전 조회합니다.
    Optional<Payment> findByOrder_OrderId(int orderId);

    /** 구매 확정과 환불 요청 동시 실행을 직렬화하기 위해 결제 행에 쓰기 잠금을 겁니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.order.orderId = :orderId")
    Optional<Payment> findLockedByOrderId(@Param("orderId") int orderId);
}
