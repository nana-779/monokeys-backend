package com.green.keyboard_project.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.cache.support.NoOpCacheManager;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FrontendRevalidationClientTests {

    @Test
    void staysDisabledWhenUrlOrSecretIsBlankOrInvalid() {
        FrontendRevalidationClient missingUrl = new FrontendRevalidationClient("", "secret");
        FrontendRevalidationClient missingSecret = new FrontendRevalidationClient("http://localhost:3000/api/revalidate", "  ");
        FrontendRevalidationClient badScheme = new FrontendRevalidationClient("ftp://localhost:3000/api/revalidate", "secret");
        FrontendRevalidationClient withFragment = new FrontendRevalidationClient("http://localhost:3000/api/revalidate#frag", "secret");
        FrontendRevalidationClient withUserInfo = new FrontendRevalidationClient("http://user:pass@localhost:3000/api/revalidate", "secret");
        FrontendRevalidationClient badHeaderSecretCR = new FrontendRevalidationClient("http://localhost:3000/api/revalidate", "bad\r\nsecret");
        FrontendRevalidationClient badHeaderSecretNonAscii = new FrontendRevalidationClient("http://localhost:3000/api/revalidate", "한글시크릿");

        assertThat(missingUrl.isEnabled()).isFalse();
        assertThat(missingSecret.isEnabled()).isFalse();
        assertThat(badScheme.isEnabled()).isFalse();
        assertThat(withFragment.isEnabled()).isFalse();
        assertThat(withUserInfo.isEnabled()).isFalse();
        assertThat(badHeaderSecretCR.isEnabled()).isFalse();
        assertThat(badHeaderSecretNonAscii.isEnabled()).isFalse();

        // 비활성 상태에서는 예외 없이 즉시 완료된다
        missingUrl.revalidateProductsAsync(List.of(1, 2)).join();
        missingSecret.revalidateAllCatalogAsync().join();
        withFragment.revalidateProductsAsync(List.of(1)).join();
        badHeaderSecretCR.revalidateProductsAsync(List.of(1)).join();
        badHeaderSecretNonAscii.revalidateAllCatalogAsync().join();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ignoresSynchronousDispatchExceptionsWithoutPropagating() {
        HttpClient failingClient = mock(HttpClient.class);
        when(failingClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IllegalArgumentException("simulated synchronous failure"));

        FrontendRevalidationClient client = new FrontendRevalidationClient(
                "http://127.0.0.1:3000/api/revalidate",
                "valid-secret",
                failingClient
        );
        CatalogCacheEvictor evictor = new CatalogCacheEvictor(new NoOpCacheManager(), client);

        evictor.evictProductAfterCommit(99);
        client.revalidateProductsAsync(List.of(99)).join();
    }

    @Test
    void sendsSecretHeaderAndProductTagsWhenEnabled() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        CopyOnWriteArrayList<String> receivedBodies = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<String> receivedSecrets = new CopyOnWriteArrayList<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/revalidate", exchange -> {
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            receivedBodies.add(new String(bytes, StandardCharsets.UTF_8));
            receivedSecrets.add(exchange.getRequestHeaders().getFirst("x-revalidate-secret"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            latch.countDown();
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            FrontendRevalidationClient client = new FrontendRevalidationClient(
                    "http://127.0.0.1:" + port + "/api/revalidate",
                    "test-shared-secret"
            );
            assertThat(client.isEnabled()).isTrue();

            client.revalidateProductsAsync(List.of(12, 15, 12)).get(3, TimeUnit.SECONDS);
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(receivedSecrets).containsExactly("test-shared-secret");
            assertThat(receivedBodies).containsExactly("{\"tags\":[\"products\",\"product-12\",\"product-15\"]}");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ignoresWebhookFailureWithoutThrowing() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/revalidate", exchange -> {
            attempts.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            FrontendRevalidationClient client = new FrontendRevalidationClient(
                    "http://127.0.0.1:" + port + "/api/revalidate",
                    "test-shared-secret"
            );
            CatalogCacheEvictor evictor = new CatalogCacheEvictor(new NoOpCacheManager(), client);
            evictor.evictProductAfterCommit(42);
            client.revalidateProductsAsync(List.of(42)).get(3, TimeUnit.SECONDS);
            assertThat(attempts.get()).isGreaterThanOrEqualTo(1);
        } finally {
            server.stop(0);
        }
    }
}
