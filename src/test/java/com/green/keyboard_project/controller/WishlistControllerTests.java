package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.wishlist.WishlistPageResponse;
import com.green.keyboard_project.dto.wishlist.WishlistProductsResponse;
import com.green.keyboard_project.dto.wishlist.WishlistStatusResponse;
import com.green.keyboard_project.global.GlobalExceptionHandler;
import com.green.keyboard_project.service.WishlistService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WishlistControllerTests {
    private static final int USER_ID = 3;
    private static final String PATH = "/api/wishlist";

    private final WishlistService service = mock(WishlistService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new WishlistController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .build();

    @BeforeEach
    void useAuthenticatedMember() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(USER_ID, null, List.of()));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void usesDefaultPaginationAndAuthenticatedMember() throws Exception {
        when(service.getItems(USER_ID, 0, 20)).thenReturn(new WishlistPageResponse(List.of(), 0, 20, 0, 0));

        mvc.perform(get(PATH).param("userId", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.pageNumber").value(0))
                .andExpect(jsonPath("$.data.pageSize").value(20));
        verify(service).getItems(USER_ID, 0, 20);
    }

    @Test
    void returnsBatchStateForDistinctRequestedProductIds() throws Exception {
        when(service.getStatuses(USER_ID, List.of(7, 9))).thenReturn(new WishlistProductsResponse(List.of(9)));

        mvc.perform(get(PATH).param("productIds", "7,9,7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.productIds[0]").value(9));
        verify(service).getStatuses(USER_ID, List.of(7, 9));
    }

    @Test
    void putAndDeleteReturnDesiredStateForAuthenticatedMember() throws Exception {
        when(service.add(USER_ID, 7)).thenReturn(new WishlistStatusResponse(7, true));
        when(service.remove(USER_ID, 7)).thenReturn(new WishlistStatusResponse(7, false));

        mvc.perform(put(PATH + "/7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wishlisted").value(true));
        mvc.perform(delete(PATH + "/7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wishlisted").value(false));
        verify(service).add(USER_ID, 7);
        verify(service).remove(USER_ID, 7);
    }

    @Test
    void rejectsRequestsWithoutPrincipal() throws Exception {
        SecurityContextHolder.clearContext();

        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).param("productIds", "7")).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH + "/7")).andExpect(status().isUnauthorized());
        mvc.perform(delete(PATH + "/7")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc", "2147483648"})
    void rejectsInvalidPathIds(String id) throws Exception {
        mvc.perform(put(PATH + "/" + id)).andExpect(status().isBadRequest());
        mvc.perform(delete(PATH + "/" + id)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1,", "1,,2", "0", "-1", "abc", "2147483648"})
    void rejectsMalformedBatchIds(String ids) throws Exception {
        mvc.perform(get(PATH).param("productIds", ids)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void rejectsInvalidPaginationAndBatchPaginationMixing() throws Exception {
        mvc.perform(get(PATH).param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("size", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("page", "-1")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("page", "2147483647")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("page", "0", "1")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("productIds", "7").param("page", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("productIds", "7").param("size", "")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void rejectsOversizedAndRepeatedBatchParameters() throws Exception {
        String ids = String.join(",", Collections.nCopies(101, "7"));
        mvc.perform(get(PATH).param("productIds", ids)).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("productIds", "7", "9")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
