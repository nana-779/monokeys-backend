package com.green.keyboard_project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.service.CustomKeycapImageCleanupService;
import com.green.keyboard_project.service.email.ResendEmailService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class CustomKeycapControllerTests {

    @TempDir
    static Path tempUploadRoot;

    @DynamicPropertySource
    static void overrideUploadPaths(DynamicPropertyRegistry registry) {
        registry.add("app.upload.directory", () -> tempUploadRoot.resolve("products").toString());
        registry.add("app.upload.custom-keycap-directory", () -> tempUploadRoot.resolve("custom-keycaps").toString());
    }

    @Autowired WebApplicationContext context;
    @Autowired CategoryRepository categoryRepository;
    @Autowired ProductRepository productRepository;
    @Autowired CustomKeycapImageCleanupService imageCleanupService;
    @MockitoBean ResendEmailService mail;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mvc;
    private Product customProduct;

    @BeforeEach
    void setup() throws Exception {
        given(mail.isConfigured()).willReturn(true);
        Path keycapUploadDir = tempUploadRoot.resolve("custom-keycaps");
        Files.createDirectories(keycapUploadDir);
        try (var stream = Files.list(keycapUploadDir)) {
            for (Path existing : stream.toList()) {
                Files.deleteIfExists(existing);
            }
        }

        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf())
                .build();

        Category keycaps = categoryRepository.save(new Category("keycaps", null, "키캡", 4));
        Category customCat = categoryRepository.save(new Category("keycap-custom", keycaps, "커스텀 풀 컬러 키캡", 19));

        Product p = new Product();
        p.setCategory(customCat);
        p.setName("커스텀 풀 컬러 키캡 (R4)");
        p.setBasePrice(2700);
        p.setStockQuantity(999);
        p.setThumbnailUrl("https://example.com/keycap-r4.jpg");
        p.setActive(true);
        p.setDeleted(false);
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        customProduct = productRepository.save(p);
    }

    @Test
    void rejectsUnauthenticatedUpload() throws Exception {
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};
        MockMultipartFile printImg = new MockMultipartFile("image", "print.png", "image/png", pngHeader);

        mvc.perform(multipart("/api/custom-keycaps/images").file(printImg))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void uploadCustomKeycapImagesStoresPngAndRejectsInvalidFile() throws Exception {
        Cookie[] cookies = signupAndLogin("keycap-upload@example.com");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};
        MockMultipartFile printImg = new MockMultipartFile("image", "print.png", "image/png", pngHeader);
        MockMultipartFile previewImg = new MockMultipartFile("previewImage", "preview.png", "image/png", pngHeader);

        mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(printImg)
                        .file(previewImg)
                        .cookie(cookies))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.imageUrl").value(containsString("/uploads/custom-keycaps/")))
                .andExpect(jsonPath("$.data.previewImageUrl").value(containsString("/uploads/custom-keycaps/")));

        try (var stream = Files.list(tempUploadRoot.resolve("custom-keycaps"))) {
            assertThat(stream.count()).isEqualTo(2);
        }

        MockMultipartFile badFile = new MockMultipartFile("image", "bad.txt", "text/plain", "not-an-image".getBytes());
        mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(badFile)
                        .cookie(cookies))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void customKeycapCartSeparatesRowsByCustomDesignData() throws Exception {
        Cookie[] cookies = signupAndLogin("keycap-cart@example.com");

        String designA = "{\"keyType\":\"R4\",\"customText\":\"A\"}";
        String designB = "{\"keyType\":\"R4\",\"customText\":\"B\"}";

        mvc.perform(post("/api/cart")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", designA))))
                .andExpect(status().isOk());

        mvc.perform(post("/api/cart")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 2, "customDesignData", designB))))
                .andExpect(status().isOk());

        String cartJson = mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andReturn().getResponse().getContentAsString();

        JsonNode data = objectMapper.readTree(cartJson).get("data");
        int firstCartItemId = data.get(0).get("cartItemId").asInt();
        int secondCartItemId = data.get(1).get("cartItemId").asInt();
        assertThat(firstCartItemId).isNotEqualTo(secondCartItemId);

        mvc.perform(patch("/api/cart/items/" + firstCartItemId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content("{\"quantity\":3}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].quantity").value(3));

        mvc.perform(delete("/api/cart/items/" + firstCartItemId).cookie(cookies))
                .andExpect(status().isOk());

        mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].customDesignData").value(designB));
    }

    @Test
    void deletesUnreferencedImageAndProtectsCartReferencedImage() throws Exception {
        Cookie[] cookies = signupAndLogin("keycap-cleanup@example.com");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};

        String orphanRes = mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(new MockMultipartFile("image", "orphan.png", "image/png", pngHeader))
                        .cookie(cookies))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String orphanUrl = objectMapper.readTree(orphanRes).path("data").path("imageUrl").asText();

        String inCartRes = mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(new MockMultipartFile("image", "in-cart.png", "image/png", pngHeader))
                        .cookie(cookies))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String inCartUrl = objectMapper.readTree(inCartRes).path("data").path("imageUrl").asText();

        String cartDesign = objectMapper.writeValueAsString(
                Map.of("keyType", "R4", "printImageUrl", inCartUrl, "previewImageUrl", inCartUrl));
        mvc.perform(post("/api/cart")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", cartDesign))))
                .andExpect(status().isOk());

        mvc.perform(delete("/api/custom-keycaps/images").param("imageUrl", orphanUrl))
                .andExpect(status().isUnauthorized());

        mvc.perform(delete("/api/custom-keycaps/images")
                        .param("imageUrl", inCartUrl)
                        .cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(false));

        mvc.perform(delete("/api/custom-keycaps/images")
                        .param("imageUrl", orphanUrl)
                        .cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        try (var stream = Files.list(tempUploadRoot.resolve("custom-keycaps"))) {
            assertThat(stream.count()).isEqualTo(1);
        }
    }

    @Test
    void cleanupOrphanFilesRemovesExpiredUnreferencedFilesOnly() throws Exception {
        Cookie[] cookies = signupAndLogin("keycap-gc@example.com");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};

        mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(new MockMultipartFile("image", "orphan.png", "image/png", pngHeader))
                        .cookie(cookies))
                .andExpect(status().isCreated());

        String keptRes = mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(new MockMultipartFile("image", "kept.png", "image/png", pngHeader))
                        .cookie(cookies))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String keptUrl = objectMapper.readTree(keptRes).path("data").path("imageUrl").asText();

        String cartDesign = objectMapper.writeValueAsString(
                Map.of("keyType", "R4", "printImageUrl", keptUrl));
        mvc.perform(post("/api/cart")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", cartDesign))))
                .andExpect(status().isOk());

        int deleted = imageCleanupService.cleanupOrphanFilesOlderThan(Duration.ZERO);
        assertThat(deleted).isEqualTo(1);

        try (var stream = Files.list(tempUploadRoot.resolve("custom-keycaps"))) {
            assertThat(stream.count()).isEqualTo(1);
        }
    }

    @Test
    void rejectsMixedProductPathAndPreservesProductImages() throws Exception {
        Cookie[] cookies = signupAndLogin("keycap-mixed-path@example.com");
        String productUuidFilename = java.util.UUID.randomUUID() + ".png";
        Path productDir = tempUploadRoot.resolve("products");
        Files.createDirectories(productDir);
        Path productImage = productDir.resolve(productUuidFilename);
        Files.write(productImage, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});

        String mixedUrl = "http://localhost:8080/uploads/custom-keycaps/x/uploads/products/" + productUuidFilename;
        mvc.perform(delete("/api/custom-keycaps/images")
                        .param("imageUrl", mixedUrl)
                        .cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(false));

        assertThat(Files.exists(productImage)).isTrue();
    }

    @Test
    void rejectsOtherUsersTempImageDeletionAndInvalidCustomDesignData() throws Exception {
        Cookie[] ownerCookies = signupAndLogin("keycap-owner@example.com");
        Cookie[] attackerCookies = signupAndLogin("keycap-attacker@example.com");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};

        String uploadedRes = mvc.perform(multipart("/api/custom-keycaps/images")
                        .file(new MockMultipartFile("image", "temp.png", "image/png", pngHeader))
                        .cookie(ownerCookies))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String uploadedUrl = objectMapper.readTree(uploadedRes).path("data").path("imageUrl").asText();

        // 타인이 미참조 임시 이미지를 삭제하려 하면 403으로 차단되고 파일이 유지된다
        mvc.perform(delete("/api/custom-keycaps/images")
                        .param("imageUrl", uploadedUrl)
                        .cookie(attackerCookies))
                .andExpect(status().isForbidden());
        try (var stream = Files.list(tempUploadRoot.resolve("custom-keycaps"))) {
            assertThat(stream.count()).isEqualTo(1);
        }

        // 최대 길이 초과 및 JSON 객체가 아닌 customDesignData 차단 확인
        String oversizedDesign = "{\"customText\":\"" + "A".repeat(8001) + "\"}";
        mvc.perform(post("/api/cart")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", oversizedDesign))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/cart")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", "not-valid-json"))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/cart")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", "[1,2,3]"))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/cart")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", "{\"keyType\":\"R1\"} garbage"))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/cart")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", "{\"keyType\":\"R1\"}{\"extra\":1}"))))
                .andExpect(status().isBadRequest());

        // 타인의 미참조 커스텀 키캡 이미지 URL을 장바구니에 첨부 시도 -> 403 차단
        String stolenDesign = objectMapper.writeValueAsString(
                Map.of("keyType", "R4", "printImageUrl", uploadedUrl, "previewImageUrl", uploadedUrl));
        mvc.perform(post("/api/cart")
                        .cookie(attackerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", stolenDesign))))
                .andExpect(status().isForbidden());

        // 외부/악성/다른 경로 URL 및 허용되지 않은 필드 차단 -> 400
        for (String badUrl : List.of(
                "https://evil.example.com/phishing.png",
                "javascript:alert(1)",
                "/uploads/products/" + java.util.UUID.randomUUID() + ".png")) {
            String badDesign = objectMapper.writeValueAsString(
                    Map.of("keyType", "R4", "previewImageUrl", badUrl));
            mvc.perform(post("/api/cart")
                            .cookie(ownerCookies)
                            .contentType("application/json")
                            .content(objectMapper.writeValueAsString(
                                    Map.of("productId", customProduct.getProductId(), "quantity", 1, "customDesignData", badDesign))))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/cart")
                        .cookie(attackerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1,
                                        "customDesignData", "{\"keyType\":\"R4\",\"injectedField\":\"" + uploadedUrl + "\"}"))))
                .andExpect(status().isBadRequest());

        // 타인이 텍스트 필드에 피해자 이미지 경로를 끼워 넣어 저장해도, 원작성자의 이미지 삭제를 방해할 수 없다
        mvc.perform(post("/api/cart")
                        .cookie(attackerCookies)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("productId", customProduct.getProductId(), "quantity", 1,
                                        "customDesignData", "{\"keyType\":\"R4\",\"customText\":\"" + uploadedUrl + "\"}"))))
                .andExpect(status().isOk());

        // 업로더 본인은 정상 삭제 가능
        mvc.perform(delete("/api/custom-keycaps/images")
                        .param("imageUrl", uploadedUrl)
                        .cookie(ownerCookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
        try (var stream = Files.list(tempUploadRoot.resolve("custom-keycaps"))) {
            assertThat(stream.count()).isZero();
        }
    }

    private Cookie[] signupAndLogin(String email) throws Exception {
        String verificationToken = issueSignupToken(email);
        mvc.perform(post("/api/users/signup")
                        .contentType("application/json")
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "Keyboard123",
                                  "name": "테스트회원",
                                  "phoneNumber": "01012345678",
                                  "defaultAddress": {"zonecode": "04524", "roadAddress": "서울 세종대로", "detailAddress": "101호"},
                                  "verificationToken": "%s",
                                  "termsConsent": {"serviceTerms": true, "privacyPolicy": true}
                                }
                                """.formatted(email, verificationToken)))
                .andExpect(status().isCreated());

        var res = mvc.perform(post("/api/auth/login")
                        .contentType("application/json")
                        .content("{\"email\":\"" + email + "\",\"password\":\"Keyboard123\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse();

        return res.getHeaders("Set-Cookie").stream()
                .map(v -> {
                    String[] pair = v.split(";", 2)[0].split("=", 2);
                    return new Cookie(pair[0], pair[1]);
                })
                .toArray(Cookie[]::new);
    }

    private String issueSignupToken(String email) throws Exception {
        var code = new AtomicReference<String>();
        given(mail.sendVerificationCode(eq(email), anyString())).willAnswer(call -> {
            code.set(call.getArgument(1));
            return "mock-delivery";
        });
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var sent = mvc.perform(post("/api/auth/email/send").contentType("application/json")
                        .content("{\"email\":\"%s\"}".formatted(email)))
                .andExpect(status().isOk()).andReturn();
        String challenge = mapper.readTree(sent.getResponse().getContentAsString())
                .path("data").path("challengeId").stringValue();
        var verified = mvc.perform(post("/api/auth/email/verify").contentType("application/json")
                        .content("{\"email\":\"%s\",\"challengeId\":\"%s\",\"code\":\"%s\"}"
                                .formatted(email, challenge, code.get())))
                .andExpect(status().isOk()).andReturn();
        return mapper.readTree(verified.getResponse().getContentAsString())
                .path("data").path("verificationToken").stringValue();
    }
}
