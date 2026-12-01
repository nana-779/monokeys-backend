package com.green.keyboard_project.controller;

import com.green.keyboard_project.exceptions.PaymentLockFailure;
import com.green.keyboard_project.service.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentControllerTests {
    private final OrderService orders = mock(OrderService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PaymentController(orders))
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .build();

    @ParameterizedTest
    @ValueSource(ints = {100, 101, 200})
    void sendsTheOriginalKeyToTheApprovalService(int length) throws Exception {
        String key = "A".repeat(length - 1) + "z";

        mvc.perform(completePayment(key)).andExpect(status().isOk());

        verify(orders).completePayment(null, "ORDER-TEST", key, 1000);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void rejectsBlankOrMissingKeysBeforeCallingTheApprovalService(String key) throws Exception {
        mvc.perform(completePayment(key)).andExpect(status().isBadRequest());

        verifyNoInteractions(orders);
    }

    @Test
    void rejectsOverlongKeysBeforeCallingTheApprovalService() throws Exception {
        mvc.perform(completePayment("A".repeat(201))).andExpect(status().isBadRequest());

        verifyNoInteractions(orders);
    }

    @Test
    void returnsExplicitRetryCodeWhenLockFailsBeforeApproval() throws Exception {
        when(orders.completePayment(null, "ORDER-TEST", "fixture", 1000))
                .thenThrow(new PaymentLockFailure.BeforeApproval());

        mvc.perform(completePayment("fixture"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.code").value("PAYMENT_APPROVAL_RETRYABLE"));
    }

    private MockHttpServletRequestBuilder completePayment(String key) {
        String jsonKey = key == null ? "null" : "\"" + key + "\"";
        return post("/api/payments/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentKey": %s, "orderId": "ORDER-TEST", "amount": 1000}
                        """.formatted(jsonKey));
    }
}
