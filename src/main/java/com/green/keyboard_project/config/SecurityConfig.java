package com.green.keyboard_project.config;

import com.green.keyboard_project.security.JwtAuthenticationFilter;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.service.AccessTokenBlacklistService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    // CSRF 토큰이 없거나 일치하지 않아 거절된 요청의 오류 코드 (응답 data.code)
    public static final String CSRF_TOKEN_INVALID = "CSRF_TOKEN_INVALID";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtTokenProvider jwtTokenProvider,
                                                   AccessTokenBlacklistService blacklistService,
                                                   @Value("${auth.cookie.secure:true}") boolean secureCookie,
                                                   @Value("${app.swagger.public-enabled:false}") boolean swaggerPublicEnabled) throws Exception {
        http
                // ETC-005 CSRF 토큰: XSRF-TOKEN 쿠키와 X-XSRF-TOKEN 헤더 값이 같아야 상태 변경 요청(POST·PUT·PATCH·DELETE) 통과
                // 인증 쿠키의 SameSite=Lax와 함께 두 겹으로 막음
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository(secureCookie))
                        // 프론트가 쿠키의 토큰을 그대로 헤더에 담아 보내므로, 토큰을 변형하지 않는 기본 처리기 사용
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        // 로그인한 요청마다 CSRF 토큰을 지우고 새로 만드는 기본 동작을 끔
                        // (세션 로그인용 동작이라, JWT 쿠키로 매 요청 인증하는 구조에서는 XSRF-TOKEN 쿠키가 계속 지워짐)
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy()))
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/login", "/api/auth/logout", "/api/auth/refresh").permitAll()
                        // 로그인 전에도 CSRF 토큰을 받아야 로그인·회원가입 POST를 보낼 수 있음
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                        // AUTH-007 카카오 로그인 시작·콜백: 로그인 전에 쓰는 경로라 누구나 접근
                        // (GET 요청이라 CSRF 토큰 검사 대상이 아니고, 대신 state 값으로 위조를 막음)
                        .requestMatchers(HttpMethod.GET, "/api/auth/kakao", "/api/auth/kakao/callback").permitAll()
                        // AUTH-009 패스워드리스 로그인 요청·결과 확인·취소: 로그인 전에 쓰는 경로라 누구나 접근 (POST라 CSRF 토큰 검사는 그대로 적용)
                        .requestMatchers(HttpMethod.POST, "/api/auth/passwordless/login",
                                "/api/auth/passwordless/login/result", "/api/auth/passwordless/login/cancel").permitAll()
                        // 회원가입은 로그인하지 않은 사용자만 요청할 수 있습니다. (로그인 상태면 403)
                        .requestMatchers("/api/users/signup").anonymous()
                        .requestMatchers("/api/auth/check-email").permitAll()
                        // 신규 회원이 로그인 전에 인증번호를 발급하고 검증할 수 있습니다.
                        .requestMatchers(HttpMethod.POST, "/api/auth/email/send", "/api/auth/email/verify").permitAll()
                        .requestMatchers("/api/auth/me").authenticated()
                        // 회원정보 수정·비밀번호 변경·비밀번호 재확인·회원탈퇴는 로그인한 회원만 접근합니다.
                        .requestMatchers("/api/users/me", "/api/users/me/**").authenticated()
                        // 전체 주문 목록 조회는 관리자(ADMIN)만 접근 가능
                        .requestMatchers(HttpMethod.GET, "/api/orders").hasRole("ADMIN")
                        // 주문 생성 및 단건 조회, 마이페이지 주문은 인증된 회원만 접근 가능
                        .requestMatchers(HttpMethod.POST, "/api/orders").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/orders/{orderId}", "/api/orders/number/{orderNumber}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/orders/me/{orderNumber}/receipt", "/api/orders/me/{orderNumber}/confirm").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/orders/me", "/api/orders/me/{orderNumber}").authenticated()
                        // 장바구니 및 커스텀 키캡 업로드/삭제 API 보호
                        .requestMatchers("/api/cart/**", "/api/custom-keycaps/**").authenticated()
                        // 찜 전용 경로의 회원 인증을 요구하고 기존 CSRF 검사를 그대로 적용한다.
                        .requestMatchers("/api/wishlist", "/api/wishlist/**").authenticated()
                        // 결제 승인 및 실패/취소 통지 API 보호
                        .requestMatchers(HttpMethod.POST, "/api/payments/complete",
                                "/api/payments/complete/recover", "/api/payments/fail").authenticated()
                        // 환불 관련 API 보호
                        .requestMatchers("/api/payments/orders/{orderNumber}/refund/eligibility").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/payments/orders/{orderNumber}/refund/history").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/payments/orders/{orderNumber}/refund/cancel",
                                "/api/payments/orders/{orderNumber}/refund/reconcile").authenticated()
                        .requestMatchers("/api/payments/orders/{orderNumber}/refund/request",
                                "/api/payments/orders/{orderNumber}/refund/request/**").authenticated()
                        // 리뷰 작성·수정·삭제·조회 및 이미지 업로드/삭제 API 보호
                        .requestMatchers("/api/reviews/**").authenticated()
                        // 커스텀 키보드 추천 계산만 비로그인 허용, 빌드 저장·조회·수정은 로그인 필요
                        .requestMatchers(HttpMethod.POST, "/api/builds/auto/recommend").permitAll()
                        .requestMatchers("/api/builds/**").authenticated()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/categories/**", "/api/products/**", "/uploads/**").permitAll()
                        // Swagger 문서는 로컬 개발(app.swagger.public-enabled=true)에서만 공개하고, 기본(운영) 환경에서는 ADMIN만 접근 허용
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/**", "/swagger-resources/**")
                        .access((authentication, context) -> swaggerPublicEnabled
                                ? new AuthorizationDecision(true)
                                : AuthorityAuthorizationManager.<RequestAuthorizationContext>hasRole("ADMIN").authorize(authentication, context))
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> writeError(res, 401, "로그인이 필요합니다."))
                        .accessDeniedHandler((req, res, ex) -> {
                            // CSRF 토큰이 없거나 다르면 권한 오류와 구분되도록 분류 코드를 함께 응답
                            // (프론트는 code로 판단해 토큰을 다시 받아 재시도)
                            if (ex instanceof CsrfException) {
                                writeError(res, 403, "유효하지 않은 요청입니다. 새로고침 후 다시 시도해 주세요.", CSRF_TOKEN_INVALID);
                                return;
                            }
                            writeError(res, 403, "접근 권한이 없습니다.");
                        }))
                .addFilterBefore(new JwtAuthenticationFilter(jwtTokenProvider, blacklistService), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    // CSRF 토큰을 담는 쿠키 (XSRF-TOKEN)
    // 프론트가 값을 읽어 헤더에 복사해야 하므로 HttpOnly를 붙이지 않음
    // Secure는 인증 쿠키와 같은 설정(auth.cookie.secure)을 따름 (ETC-004)
    private static CookieCsrfTokenRepository csrfTokenRepository(boolean secureCookie) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.secure(secureCookie).sameSite("Lax"));
        return repository;
    }

    // 프론트 단일 출처에서 쿠키를 포함한 요청 허용 (운영 도메인에서는 localhost 루프백을 자동 추가하지 않음)
    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${cors.allowed-origin:http://localhost:3000}") String allowedOrigin) {
        String trimmedOrigin = allowedOrigin.trim();
        List<String> origins = ("http://localhost:3000".equals(trimmedOrigin) || trimmedOrigin.startsWith("http://localhost:"))
                ? List.of(trimmedOrigin, "http://127.0.0.1:3000")
                : List.of(trimmedOrigin);

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        // 다른 출처의 가입 화면에서도 429 응답에 담긴 서버의 재요청 대기 시간을 읽을 수 있게 합니다.
        config.addExposedHeader(HttpHeaders.RETRY_AFTER);
        config.setAllowCredentials(true); // 쿠키 전달 허용 (허용 주소에 * 사용 불가)
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    // Security 단계 오류도 팀 ApiResponse 형식({ success, message })으로 응답
    private static void writeError(HttpServletResponse res, int status, String message) throws IOException {
        writeError(res, status, message, null);
    }

    // code가 있으면 data.code에 담음 (프론트 api-client가 data.code를 읽음)
    private static void writeError(HttpServletResponse res, int status, String message, String code) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String data = code == null ? "null" : "{\"code\":\"" + code + "\"}";
        res.getWriter().write("{\"success\":false,\"message\":\"" + message + "\",\"data\":" + data + "}");
    }
}
