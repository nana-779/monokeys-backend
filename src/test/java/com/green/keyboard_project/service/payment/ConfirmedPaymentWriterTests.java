package com.green.keyboard_project.service.payment;

import com.green.keyboard_project.dto.payment.TossPaymentResponse;
import com.green.keyboard_project.entity.Order;
import com.green.keyboard_project.entity.Payment;
import jakarta.persistence.Column;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ConfirmedPaymentWriterTests {
    private final EntityManager entityManager = mock(EntityManager.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ConfirmedPaymentWriter writer = new ConfirmedPaymentWriter(entityManager, transactions);

    @Test
    void mapsTheProviderKeyToA200CharacterColumn() throws NoSuchFieldException {
        Column column = Payment.class.getDeclaredField("pgTid").getAnnotation(Column.class);

        assertThat(column.length()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 101, 200})
    void passesTheFullKeyToPersistence(int length) {
        String key = "A".repeat(length - 1) + "~";
        Order order = new Order();
        order.setOrderNumber("ORDER-TEST");
        order.setFinalPayAmount(1000);
        order.setOrderStatus(Order.OrderStatusType.PENDING);
        when(entityManager.find(Order.class, 7, LockModeType.PESSIMISTIC_WRITE)).thenReturn(order);
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        @SuppressWarnings("unchecked")
        TypedQuery<Payment> payments = mock(TypedQuery.class);
        when(entityManager.createQuery(anyString(), eq(Payment.class))).thenReturn(payments);
        when(payments.setParameter("id", 7)).thenReturn(payments);
        when(payments.getResultList()).thenReturn(List.of());

        assertThat(writer.saveDone(7, approvedPayment(key))).isEqualTo(ConfirmedPaymentWriter.Outcome.SAVED);

        var savedPayment = ArgumentCaptor.forClass(Payment.class);
        verify(entityManager).persist(savedPayment.capture());
        assertThat(savedPayment.getValue().getPgTid()).isEqualTo(key);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"with a space", "한글"})
    void rejectsKeysOutsideTheExistingCharacterPolicy(String key) {
        assertRejectedBeforePersistence(key);
    }

    @Test
    void rejectsKeysLongerThanTheColumn() {
        assertRejectedBeforePersistence("A".repeat(201));
    }

    private void assertRejectedBeforePersistence(String key) {
        assertThatThrownBy(() -> writer.saveDone(7, approvedPayment(key)))
                .isInstanceOf(ConfirmedPaymentWriter.PersistenceProblem.class)
                .hasMessage("PAYMENT_KEY_SCHEMA_LIMIT");
        verifyNoInteractions(entityManager, transactions);
    }

    private TossPaymentResponse approvedPayment(String key) {
        return new TossPaymentResponse(key, "ORDER-TEST", 1000, "KRW", "DONE", "카드",
                OffsetDateTime.parse("2026-11-30T10:00:00+09:00"));
    }
}
