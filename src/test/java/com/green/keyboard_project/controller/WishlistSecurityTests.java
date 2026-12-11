package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.SecurityConfig;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.global.GlobalExceptionHandler;
import com.green.keyboard_project.repository.AddressRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.RefreshTokenRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.WishlistRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.service.AccessTokenBlacklistService;
import com.green.keyboard_project.service.AuthService;
import com.green.keyboard_project.service.LoginAttemptService;
import com.green.keyboard_project.service.WishlistService;
import com.green.keyboard_project.service.WishlistRegistrationLocks;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(WishlistSecurityTests.WebConfig.class)
class WishlistSecurityTests {
    private static final String PATH = "/api/wishlist";
    private static final String CSRF_COOKIE = "XSRF-TOKEN";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";
    private static final int MEMBER = 3;
    private static final int OTHER_MEMBER = 9;
    private static final int PRODUCT = 7;
    private static final long MINUTE_MS = 60_000L;
    private static final String TEST_KEY = Base64.getEncoder()
            .encodeToString(Keys.secretKeyFor(SignatureAlgorithm.HS256).getEncoded());

    @Autowired private WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter securityFilter;
    @Autowired private JwtTokenProvider tokens;
    @MockitoBean private UserRepository users;
    @MockitoBean private WishlistRepository wishlists;
    @MockitoBean private WishlistRegistrationLocks registrationLocks;
    @MockitoBean private ProductRepository products;
    @MockitoBean private RefreshTokenRepository refreshTokens;
    @MockitoBean private AddressRepository addresses;
    @MockitoBean private LoginAttemptService loginAttempts;
    @MockitoBean private AccessTokenBlacklistService blacklist;
    @MockitoBean private PlatformTransactionManager transactions;
    private MockMvc mvc;

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SecurityConfig.class, CsrfController.class, AuthController.class, AuthCookieFactory.class,
            GlobalExceptionHandler.class, AuthService.class, WishlistService.class, WishlistController.class})
    static class WebConfig {
        @Bean
        JwtTokenProvider jwtTokenProvider() {
            return new JwtTokenProvider(TEST_KEY, MINUTE_MS, MINUTE_MS);
        }
    }

    @Test
    void jwtAndMatchingCsrfPermitPutAndDelete() throws Exception {
        stubUser(MEMBER, false);
        Product product = new Product();
        product.setProductId(PRODUCT);
        product.setActive(true);
        when(products.findById(PRODUCT)).thenReturn(Optional.of(product));
        when(wishlists.existsByUser_UserIdAndProduct_ProductId(MEMBER, PRODUCT)).thenReturn(true);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Cookie token = accessCookie(MEMBER);
        Cookie csrf = issueCsrfCookie();

        mvc.perform(request(HttpMethod.PUT, PATH + "/{id}", PRODUCT)
                        .cookie(token, csrf).header(CSRF_HEADER, csrf.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wishlisted").value(true));
        mvc.perform(request(HttpMethod.DELETE, PATH + "/{id}", PRODUCT)
                        .cookie(token, csrf).header(CSRF_HEADER, csrf.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wishlisted").value(false));

        verify(wishlists).existsByUser_UserIdAndProduct_ProductId(MEMBER, PRODUCT);
        verify(wishlists).deleteByUserAndProduct(MEMBER, PRODUCT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUT", "DELETE"})
    void authenticatedWritesRequireBothCsrfCookieAndMatchingHeader(String method) throws Exception {
        HttpMethod verb = HttpMethod.valueOf(method);
        Cookie token = accessCookie(MEMBER);
        Cookie csrf = issueCsrfCookie();

        assertCsrfRejected(request(verb, PATH + "/{id}", PRODUCT).cookie(token));
        assertCsrfRejected(request(verb, PATH + "/{id}", PRODUCT).cookie(token, csrf));
        assertCsrfRejected(request(verb, PATH + "/{id}", PRODUCT).cookie(token).header(CSRF_HEADER, csrf.getValue()));
        assertCsrfRejected(request(verb, PATH + "/{id}", PRODUCT).cookie(token, csrf).header(CSRF_HEADER, "mismatch"));
        verifyNoInteractions(users, wishlists, products, transactions);
    }

    @Test
    void securityFilterRejectsAnonymousAndExpiredCredentialsBeforeMvc() throws Exception {
        var expiredProvider = new JwtTokenProvider(TEST_KEY, -MINUTE_MS, MINUTE_MS);
        Cookie expired = new Cookie(AuthCookieFactory.ACCESS_COOKIE,
                expiredProvider.createAccessToken(MEMBER, User.RoleType.USER));
        Cookie csrf = issueCsrfCookie();

        mvc.perform(get(PATH)).andExpect(status().isUnauthorized())
                .andExpect(result -> assertThat(result.getHandler()).isNull());
        for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            mvc.perform(request(method, PATH + "/{id}", PRODUCT)
                            .cookie(csrf).header(CSRF_HEADER, csrf.getValue()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(result -> assertThat(result.getHandler()).isNull());
            mvc.perform(request(method, PATH + "/{id}", PRODUCT)
                            .cookie(expired, csrf).header(CSRF_HEADER, csrf.getValue()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(result -> assertThat(result.getHandler()).isNull());
        }
        mvc.perform(get(PATH).param("productIds", "7").cookie(expired)).andExpect(status().isUnauthorized())
                .andExpect(result -> assertThat(result.getHandler()).isNull());
        verifyNoInteractions(users, wishlists, products, transactions);
    }

    @Test
    void deletedMemberWithSignedJwtIsRejectedByRealActiveMemberCheck() throws Exception {
        stubUser(MEMBER, true);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Cookie token = accessCookie(MEMBER);
        Cookie csrf = issueCsrfCookie();

        mvc.perform(get(PATH).cookie(token)).andExpect(handler().handlerType(WishlistController.class))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).param("productIds", "7").cookie(token)).andExpect(status().isUnauthorized());
        for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            mvc.perform(request(method, PATH + "/{id}", PRODUCT)
                            .cookie(token, csrf).header(CSRF_HEADER, csrf.getValue()))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(wishlists, products);
    }

    @Test
    void signedMemberCannotReadOrDeleteAnotherMembersWishlist() throws Exception {
        stubUser(MEMBER, false);
        stubUser(OTHER_MEMBER, false);
        when(wishlists.findVisibleProductIds(MEMBER, List.of(PRODUCT))).thenReturn(List.of(PRODUCT));
        when(wishlists.findVisibleProductIds(OTHER_MEMBER, List.of(PRODUCT))).thenReturn(List.of());
        Cookie otherToken = accessCookie(OTHER_MEMBER);
        Cookie csrf = issueCsrfCookie();

        mvc.perform(get(PATH).param("productIds", "7").param("userId", String.valueOf(MEMBER)).cookie(otherToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.productIds").isEmpty());
        mvc.perform(request(HttpMethod.DELETE, PATH + "/{id}", PRODUCT)
                        .param("userId", String.valueOf(MEMBER)).cookie(otherToken, csrf)
                        .header(CSRF_HEADER, csrf.getValue()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.wishlisted").value(false));
        mvc.perform(get(PATH).param("productIds", "7").cookie(accessCookie(MEMBER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.productIds[0]").value(PRODUCT));
        verify(wishlists, never()).deleteByUserAndProduct(MEMBER, PRODUCT);
        verify(wishlists).deleteByUserAndProduct(OTHER_MEMBER, PRODUCT);
    }

    @Test
    void existingAuthRoutesKeepTheirPublicOrProtectedBehavior() throws Exception {
        Cookie csrf = issueCsrfCookie();

        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized())
                .andExpect(result -> assertThat(result.getHandler()).isNull());
        mvc.perform(post("/api/auth/login").cookie(csrf).header(CSRF_HEADER, csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(handler().handlerType(AuthController.class)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/logout").cookie(csrf).header(CSRF_HEADER, csrf.getValue()))
                .andExpect(handler().handlerType(AuthController.class)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/refresh").cookie(csrf).header(CSRF_HEADER, csrf.getValue()))
                .andExpect(handler().handlerType(AuthController.class)).andExpect(status().isUnauthorized());
    }

    @BeforeEach
    void configureMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
        when(registrationLocks.withWaitLimits(any())).thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
    }

    private Cookie issueCsrfCookie() throws Exception {
        var result = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk())
                .andExpect(cookie().exists(CSRF_COOKIE))
                .andExpect(jsonPath("$.data.headerName").value(CSRF_HEADER))
                .andReturn();
        return Objects.requireNonNull(result.getResponse().getCookie(CSRF_COOKIE));
    }

    private void assertCsrfRejected(RequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.code").value(SecurityConfig.CSRF_TOKEN_INVALID))
                .andExpect(result -> assertThat(result.getHandler()).isNull());
    }

    private Cookie accessCookie(int memberId) {
        return new Cookie(AuthCookieFactory.ACCESS_COOKIE, tokens.createAccessToken(memberId, User.RoleType.USER));
    }

    private void stubUser(int memberId, boolean deleted) {
        User user = new User();
        user.setUserId(memberId);
        user.setDeleted(deleted);
        when(users.findById(memberId)).thenReturn(Optional.of(user));
    }
}
