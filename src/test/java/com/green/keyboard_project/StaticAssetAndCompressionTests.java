package com.green.keyboard_project;

import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.service.email.ResendEmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:static_compression_test;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE",
                "spring.config.import=",
                "server.compression.enabled=true",
                "server.compression.min-response-size=1024",
                "server.compression.mime-types=application/json,application/xml,text/html,text/xml,text/plain,text/css,application/javascript"
        }
)
class StaticAssetAndCompressionTests {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void registerUploadDirs(DynamicPropertyRegistry registry) {
        registry.add("app.upload.directory", () -> tempDir.resolve("products").toString());
        registry.add("app.upload.custom-keycap-directory", () -> tempDir.resolve("custom-keycaps").toString());
        registry.add("app.upload.review-directory", () -> tempDir.resolve("reviews").toString());
    }

    @MockitoBean
    ResendEmailService resendEmailService;

    @LocalServerPort
    int port;

    @Autowired
    CategoryRepository categoryRepository;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void setup() {
        categoryRepository.deleteAll();
    }

    @Test
    void uploadedImagesServeLongTermCacheControlHeaders() throws Exception {
        byte[] samplePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (String folder : new String[]{"products", "custom-keycaps", "reviews"}) {
            Path dir = tempDir.resolve(folder);
            Files.createDirectories(dir);
            String filename = "11111111-1111-1111-1111-111111111111.png";
            Files.write(dir.resolve(filename), samplePng);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/uploads/" + folder + "/" + filename))
                    .GET()
                    .build();

            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.statusCode()).isEqualTo(200);
            String cacheControl = response.headers().firstValue(HttpHeaders.CACHE_CONTROL).orElse("");
            assertThat(cacheControl)
                    .contains("max-age=2592000")
                    .contains("immutable")
                    .doesNotContain("no-store");
            if ("custom-keycaps".equals(folder)) {
                assertThat(cacheControl)
                        .contains("private")
                        .doesNotContain("public");
            } else {
                assertThat(cacheControl)
                        .contains("public")
                        .doesNotContain("private");
            }
            assertThat(response.body()).isEqualTo(samplePng);
        }
    }

    @Test
    void largeJsonApiResponsesAreGzipCompressed() throws Exception {
        for (int i = 1; i <= 25; i++) {
            Category c = new Category();
            c.setCategoryId("cat-" + i);
            c.setName("테스트 카테고리 " + i + " - 커스텀 기계식 키보드 파츠");
            c.setDisplayOrder(i);
            categoryRepository.save(c);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/categories"))
                .header(HttpHeaders.ACCEPT_ENCODING, "gzip")
                .GET()
                .build();

        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_ENCODING)).contains("gzip");

        String decompressed;
        try (GZIPInputStream gzipIn = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
            decompressed = new String(gzipIn.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(decompressed).contains("\"success\":true").contains("테스트 카테고리 25");
        assertThat(response.body().length).isLessThan(decompressed.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void mainApplicationPropertiesEnablesCompression() throws Exception {
        Properties props = new Properties();
        Path mainProps = Path.of("src/main/resources/application.properties");
        assertThat(Files.exists(mainProps)).isTrue();
        try (InputStream in = Files.newInputStream(mainProps)) {
            props.load(in);
        }
        assertThat(props.getProperty("server.compression.enabled")).isEqualTo("true");
        assertThat(props.getProperty("server.compression.min-response-size")).isEqualTo("1024");
        assertThat(props.getProperty("server.compression.mime-types")).contains("application/json");
    }
}
