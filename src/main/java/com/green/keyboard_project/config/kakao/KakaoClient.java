package com.green.keyboard_project.config.kakao;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Duration;

// 카카오 서버와 통신하는 곳 (code → 카카오 토큰 → 회원 정보)
// 카카오 토큰은 회원 정보를 받는 데 한 번만 쓰고 저장하지 않음
@Component
public class KakaoClient {

    private static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";
    private static final String USER_INFO_URL = "https://kapi.kakao.com/v2/user/me";
    private static final String UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";

    private final KakaoProperties properties;
    private final RestClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public KakaoClient(KakaoProperties properties) {
        this(properties, defaultBuilder());
    }

    // 테스트에서는 가짜 응답을 주는 builder를 넣어 실제 카카오에 요청하지 않음
    KakaoClient(KakaoProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.http = builder.build();
    }

    // 카카오 서버가 느리거나 응답이 없을 때 무한정 기다리지 않도록 시간 제한,
    // 예상하지 못한 다른 주소로 요청이 넘어가지 않도록 리다이렉트 금지
    private static RestClient.Builder defaultBuilder() {
        HttpClient transport = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory);
    }

    // 콜백으로 받은 code로 카카오 회원 정보 가져오기
    public KakaoUser fetchUser(String code) {
        String accessToken = requestAccessToken(code);
        return requestUserInfo(accessToken);
    }

    // 1단계: code를 카카오 토큰으로 교환
    // 클라이언트 시크릿을 같이 보내서 우리 서버가 보낸 요청임을 증명
    private String requestAccessToken(String code) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        form.add("redirect_uri", properties.redirectUri());
        form.add("code", code);

        JsonNode body = call(() -> http.post()
                .uri(TOKEN_URL)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(String.class), "카카오 토큰 발급 실패");

        String accessToken = body.path("access_token").asText("");
        if (accessToken.isBlank()) throw new KakaoLoginException("카카오 토큰 응답에 access_token 없음");
        return accessToken;
    }

    // 2단계: 카카오 토큰으로 회원 정보 조회
    private KakaoUser requestUserInfo(String accessToken) {
        JsonNode body = call(() -> http.get()
                .uri(USER_INFO_URL)
                .headers(h -> h.setBearerAuth(accessToken))
                .retrieve()
                .body(String.class), "카카오 회원 정보 조회 실패");

        String id = body.path("id").asText("");
        JsonNode account = body.path("kakao_account");
        String email = account.path("email").asText("");
        // 유효(is_email_valid: 다른 계정으로 넘어가 만료되지 않음)하고 인증된(is_email_verified) 이메일만 인정
        boolean emailVerified = account.path("is_email_valid").asBoolean(false)
                && account.path("is_email_verified").asBoolean(false);
        String nickname = account.path("profile").path("nickname").asText("");

        if (id.isBlank()) throw new KakaoLoginException("카카오 회원 정보에 회원번호 없음");
        return new KakaoUser(id, email, emailVerified, nickname);
    }

    // 탈퇴 시 카카오 연결 끊기: 카카오 쪽 동의 기록을 지워 "연결된 서비스"에서 우리 서비스가 사라지게 함
    // 사용자 카카오 토큰을 저장하지 않으므로, 어드민 키 + 카카오 회원번호로 서버에서 요청
    public void unlink(String kakaoUserId) {
        String adminKey = properties.adminKey();
        if (adminKey == null || adminKey.isBlank()) {
            throw new KakaoLoginException("카카오 어드민 키 없음");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("target_id_type", "user_id");
        form.add("target_id", kakaoUserId);

        call(() -> http.post()
                .uri(UNLINK_URL)
                .header("Authorization", "KakaoAK " + adminKey)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(String.class), "카카오 연결 끊기 실패");
    }

    // 카카오 요청 공통 처리: 실패하면 KakaoLoginException으로 바꿈
    // 응답 원문에는 토큰 등이 들어 있을 수 있어 예외 메시지에 넣지 않음
    private JsonNode call(java.util.function.Supplier<String> request, String failMessage) {
        try {
            String raw = request.get();
            if (raw == null || raw.isBlank()) throw new KakaoLoginException(failMessage + ": 빈 응답");
            return json.readTree(raw);
        } catch (KakaoLoginException e) {
            throw e;
        } catch (RestClientException e) {
            throw new KakaoLoginException(failMessage + ": " + e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            throw new KakaoLoginException(failMessage + ": 응답 형식 오류");
        }
    }
}
