package com.green.keyboard_project.config.passwordless;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

// 패스워드리스 서빙 API와 통신하는 곳
// 서빙 API 응답 형식: { "result": true/false, "msg": "...", "code": "000.0", "data": {...} }
// 모든 요청의 userId에는 "monokeys_" + 회원 이메일을 사용함
@Component
public class PasswordlessClient {

    static final String USER_ID_PREFIX = "monokeys_";
    private static final String CODE_EXPIRED = "000.1";   // 로그인 요청 유효 시간이 지남

    private final PasswordlessProperties properties;
    private final RestClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public PasswordlessClient(PasswordlessProperties properties) {
        this(properties, defaultBuilder());
    }

    // 테스트에서는 가짜 응답을 주는 builder를 넣어 실제 서빙 API에 요청하지 않음
    PasswordlessClient(PasswordlessProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        // 주소가 없으면 서버는 그대로 켜지고, 호출할 때 UNAVAILABLE로 안내함
        if (properties.isConfigured()) {
            builder.baseUrl(properties.apiBaseUrl().trim());
        }
        this.http = builder.build();
    }

    // 서빙 API가 멈춰도 우리 서버가 오래 기다리지 않도록 연결 3초, 응답 5초로 제한하고
    // 예상하지 못한 다른 주소로 요청이 넘어가지 않도록 리다이렉트 금지
    private static RestClient.Builder defaultBuilder() {
        HttpClient transport = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(factory);
    }

    // 1. 등록 여부 확인 (GET /status)
    public boolean isRegistered(String email) {
        JsonNode data = dataOf(request(HttpMethod.GET, "/api/passwordless/status",
                params("userId", userId(email)), "등록 여부 조회 실패"), "등록 여부 조회 실패");
        return data.path("exist").asBoolean(false);
    }

    // 2. 등록 요청 → QR 발급 (POST /register)
    public PasswordlessRegistration register(String email) {
        JsonNode data = dataOf(request(HttpMethod.POST, "/api/passwordless/register",
                params("userId", userId(email)), "등록 요청 실패"), "등록 요청 실패");
        String qr = data.path("qr").asText("");
        if (qr.isBlank()) throw new PasswordlessException(PasswordlessException.Kind.FAILED, "등록 응답에 QR 없음");
        return new PasswordlessRegistration(qr, data.path("terms").asInt(0),
                data.path("serverUrl").asText(""), data.path("registerKey").asText(""));
    }

    // 3. 로그인 요청 → 사용자 앱으로 승인 요청 (POST /login-trigger)
    // ip는 사용자 IP (request.getRemoteAddr()로 받은 값)
    public PasswordlessLoginTicket requestLogin(String email, String ip) {
        JsonNode data = dataOf(request(HttpMethod.POST, "/api/passwordless/login-trigger",
                params("userId", userId(email), "ip", ip), "로그인 요청 실패"), "로그인 요청 실패");
        String sessionId = data.path("sessionId").asText("");
        if (sessionId.isBlank()) throw new PasswordlessException(PasswordlessException.Kind.FAILED, "로그인 응답에 sessionId 없음");
        return new PasswordlessLoginTicket(sessionId, data.path("term").asInt(0), data.path("servicePassword").asText(""));
    }

    // 4. 승인 결과 확인 (GET /result)
    // 성공 여부는 반드시 auth == "Y"로만 판단 (hash는 대기 중에도 채워져 옴)
    public PasswordlessAuthResult checkResult(String email, String sessionId) {
        JsonNode body = request(HttpMethod.GET, "/api/passwordless/result",
                params("userId", userId(email), "sessionId", sessionId), "결과 확인 실패");
        if (!body.path("result").asBoolean(false) && CODE_EXPIRED.equals(body.path("code").asText(""))) {
            return PasswordlessAuthResult.EXPIRED;
        }
        String auth = dataOf(body, "결과 확인 실패").path("auth").asText("");
        return switch (auth) {
            case "Y" -> PasswordlessAuthResult.APPROVED;
            case "C" -> PasswordlessAuthResult.CANCELLED;
            default -> PasswordlessAuthResult.PENDING;
        };
    }

    // 5. 승인 대기 취소 (POST /cancel)
    public void cancel(String email, String sessionId) {
        dataOf(request(HttpMethod.POST, "/api/passwordless/cancel",
                params("userId", userId(email), "sessionId", sessionId), "취소 요청 실패"), "취소 요청 실패");
    }

    // 6. 등록 해제 (POST /withdrawal)
    public void withdraw(String email) {
        dataOf(request(HttpMethod.POST, "/api/passwordless/withdrawal",
                params("userId", userId(email)), "해제 요청 실패"), "해제 요청 실패");
    }

    static String userId(String email) {
        return USER_ID_PREFIX + email;
    }

    // 서빙 API 요청 공통 처리
    // 값은 URI 변수로 넣어 이메일의 '+', '@' 같은 문자도 안전하게 인코딩되게 함
    // 응답 원문에는 세션 ID 등이 들어 있을 수 있어 예외 메시지에 넣지 않음
    private JsonNode request(HttpMethod method, String path, Map<String, String> params, String failMessage) {
        if (!properties.isConfigured()) {
            throw new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, failMessage + ": 서빙 API 주소 없음");
        }
        String raw;
        try {
            raw = http.method(method)
                    .uri(builder -> {
                        builder.path(path);
                        params.keySet().forEach(name -> builder.queryParam(name, "{" + name + "}"));
                        return builder.build(params);
                    })
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw new PasswordlessException(PasswordlessException.Kind.FAILED,
                    failMessage + ": HTTP " + e.getStatusCode().value());
        } catch (RestClientException e) {
            // 연결 실패, 시간 초과
            throw new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE,
                    failMessage + ": " + e.getClass().getSimpleName());
        }
        if (raw == null || raw.isBlank()) {
            throw new PasswordlessException(PasswordlessException.Kind.FAILED, failMessage + ": 빈 응답");
        }
        try {
            return json.readTree(raw);
        } catch (RuntimeException e) {
            throw new PasswordlessException(PasswordlessException.Kind.FAILED, failMessage + ": 응답 형식 오류");
        }
    }

    // result가 true일 때만 data를 꺼냄. 실패면 서빙 API 응답 코드만 메시지에 남김
    private JsonNode dataOf(JsonNode body, String failMessage) {
        if (!body.path("result").asBoolean(false)) {
            throw new PasswordlessException(PasswordlessException.Kind.FAILED,
                    failMessage + ": code=" + body.path("code").asText(""));
        }
        return body.path("data");
    }

    private static Map<String, String> params(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
