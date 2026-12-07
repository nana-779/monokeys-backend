package com.green.keyboard_project.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * 백엔드 카탈로그 캐시 무효화 시 프론트엔드(Next.js /api/revalidate)에도
 * 변경 태그를 비동기로 통지해 SSR 캐시(30초 TTL) 지연을 없앱니다.
 * URL 또는 비밀키가 비어 있으면 조용히 건너뛰어 미설정 개발 환경에 영향을 주지 않습니다.
 */
@Slf4j
@Component
public class FrontendRevalidationClient {

    private static final int MAX_TAGS_PER_REQUEST = 100;
    private static final Pattern ALLOWED_TAG_PATTERN = Pattern.compile("^(products|categories|product-\\d+)$");
    private static final Duration CONNECT_TIMEOUT = Duration.ofMillis(1500);
    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(2000);

    private final URI endpoint;
    private final String secret;
    private final HttpClient httpClient;

    @Autowired
    public FrontendRevalidationClient(
            @Value("${app.frontend.revalidate-url:}") String revalidateUrl,
            @Value("${app.frontend.revalidate-secret:}") String revalidateSecret
    ) {
        this(
                revalidateUrl,
                revalidateSecret,
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
        );
    }

    FrontendRevalidationClient(String revalidateUrl, String revalidateSecret, HttpClient httpClient) {
        URI parsedEndpoint = parseEndpoint(revalidateUrl);
        String parsedSecret = parseSecret(parsedEndpoint, revalidateSecret);
        this.endpoint = parsedSecret.isEmpty() ? null : parsedEndpoint;
        this.secret = this.endpoint == null ? "" : parsedSecret;
        this.httpClient = httpClient;
    }

    public boolean isEnabled() {
        return endpoint != null && !secret.isEmpty();
    }

    public CompletableFuture<Void> revalidateProductsAsync(Collection<Integer> productIds) {
        if (!isEnabled() || productIds == null || productIds.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        Set<String> tags = new LinkedHashSet<>();
        tags.add("products");
        for (Integer id : productIds) {
            if (id != null && id > 0) {
                tags.add("product-" + id);
            }
        }
        return revalidateTagsAsync(tags);
    }

    public CompletableFuture<Void> revalidateAllCatalogAsync() {
        if (!isEnabled()) {
            return CompletableFuture.completedFuture(null);
        }
        return revalidateTagsAsync(List.of("products", "categories"));
    }

    public CompletableFuture<Void> revalidateTagsAsync(Collection<String> rawTags) {
        if (!isEnabled() || rawTags == null || rawTags.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<String> validTags = rawTags.stream()
                .filter(tag -> tag != null && ALLOWED_TAG_PATTERN.matcher(tag).matches())
                .distinct()
                .toList();
        if (validTags.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }

        List<CompletableFuture<Void>> dispatches = new ArrayList<>();
        for (int start = 0; start < validTags.size(); start += MAX_TAGS_PER_REQUEST) {
            List<String> chunk = validTags.subList(start, Math.min(start + MAX_TAGS_PER_REQUEST, validTags.size()));
            dispatches.add(dispatchChunk(chunk));
        }
        return CompletableFuture.allOf(dispatches.toArray(CompletableFuture[]::new));
    }

    private CompletableFuture<Void> dispatchChunk(List<String> tags) {
        try {
            String payload = toJsonPayload(tags);
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("x-revalidate-secret", secret)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .handle((response, error) -> {
                        if (error != null) {
                            log.warn("프론트엔드 캐시 무효화 웹훅 호출 실패(본 트랜잭션 영향 없음): {}", error.getMessage());
                            return null;
                        }
                        if (response.statusCode() < 200 || response.statusCode() >= 300) {
                            log.warn("프론트엔드 캐시 무효화 웹훅 비정상 응답: status={}", response.statusCode());
                        }
                        return null;
                    });
        } catch (RuntimeException synchronousError) {
            log.warn("프론트엔드 캐시 무효화 웹훅 요청 생성·전송 실패(본 트랜잭션 영향 없음): {}", synchronousError.getMessage());
            return CompletableFuture.completedFuture(null);
        }
    }

    private static URI parseEndpoint(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                log.warn("지원하지 않는 revalidate-url 스킴으로 비활성화합니다: {}", scheme);
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                log.warn("호스트가 없는 app.frontend.revalidate-url 설정으로 비활성화합니다: {}", rawUrl);
                return null;
            }
            if (uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                log.warn("fragment 또는 userinfo가 포함된 revalidate-url은 사용할 수 없어 비활성화합니다.");
                return null;
            }
            HttpRequest.newBuilder(uri);
            return uri;
        } catch (IllegalArgumentException invalid) {
            log.warn("잘못된 app.frontend.revalidate-url 설정으로 비활성화합니다: {}", rawUrl);
            return null;
        }
    }

    private static String parseSecret(URI validatedEndpoint, String rawSecret) {
        if (validatedEndpoint == null || rawSecret == null || rawSecret.isBlank()) {
            return "";
        }
        String trimmed = rawSecret.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch < 0x20 || ch >= 0x7F) {
                log.warn("HTTP 헤더에 사용할 수 없는 문자가 포함된 revalidate-secret 설정으로 비활성화합니다.");
                return "";
            }
        }
        try {
            HttpRequest.newBuilder(validatedEndpoint).header("x-revalidate-secret", trimmed);
            return trimmed;
        } catch (IllegalArgumentException invalid) {
            log.warn("유효하지 않은 HTTP 헤더 값인 revalidate-secret 설정으로 비활성화합니다.");
            return "";
        }
    }

    private static String toJsonPayload(List<String> tags) {
        StringBuilder sb = new StringBuilder("{\"tags\":[");
        for (int i = 0; i < tags.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(tags.get(i)).append('"');
        }
        sb.append("]}");
        return sb.toString();
    }
}
