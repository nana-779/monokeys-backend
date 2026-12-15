package com.green.keyboard_project;

import com.green.keyboard_project.dto.CreateProductRequest;
import com.green.keyboard_project.dto.UpdateProductRequest;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductImage;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductImageRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.service.AdminProductService;
import com.green.keyboard_project.service.ProductService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import com.green.keyboard_project.service.ProductImageStorageService;
import static org.mockito.Mockito.*;
import static org.hamcrest.Matchers.hasItem;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class AdminProductSyncTests {

    @Autowired WebApplicationContext context;
    @Autowired AdminProductService adminProductService;
    @Autowired ProductService productService;
    @Autowired CategoryRepository categoryRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductImageRepository productImageRepository;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired AuthCookieFactory cookieFactory;

    private MockMvc mvc;
    private Category subCategory;
    private Cookie adminCookie;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf())
                .build();

        Category parent = categoryRepository.save(new Category("housing", null, "하우징", 1));
        subCategory = categoryRepository.save(new Category("housing-alu", parent, "알루미늄", 1));

        String token = jwtTokenProvider.createAccessToken(9999, User.RoleType.ADMIN);
        adminCookie = new Cookie(cookieFactory.accessCookie(token).getName(), token);
    }

    @MockitoSpyBean ProductImageStorageService storage;

    @ParameterizedTest
    @CsvSource({
            "false, false, 0, -1, 400, image",
            "true, true, 0, -1, 400, 대표 이미지 파일이 비어 있습니다.",
            "true, false, 10, 1, 400, 상세 이미지 2번째 파일이 비어 있습니다.",
            "true, false, 10, -1, 400, 최대 10장",
            "true, false, 0, -1, 201, 성공",
            "true, false, 9, -1, 201, 성공"
    })
    void validatesImagesBeforeStoring(boolean primary, boolean emptyPrimary, int detailCount,
                                       int emptyDetail, int expectedStatus, String message) throws Exception {
        String json = """
                {"categoryId":"housing-alu","name":"이미지 테스트","basePrice":10000,"stockQuantity":1}
                """;
        var request = MockMvcRequestBuilders.multipart("/api/admin/products")
                .file(new MockMultipartFile("product", "", "application/json", json.getBytes(StandardCharsets.UTF_8)));
        if (primary) {
            request.file(new MockMultipartFile("image", "primary.png", "image/png", new byte[emptyPrimary ? 0 : 1]));
        }
        for (int i = 0; i < detailCount; i++) {
            request.file(new MockMultipartFile("detailImages", i + ".png", "image/png", new byte[i == emptyDetail ? 0 : 1]));
        }
        doReturn("/uploads/products/test.png").when(storage).store(any());
        var result = mvc.perform(request.cookie(adminCookie)).andExpect(status().is(expectedStatus));
        if (expectedStatus == 400) {
            result.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString(message)));
            verify(storage, never()).store(any());
        } else {
            verify(storage, times(1 + detailCount)).store(any());
        }
    }

    @Test
    void documentsRequiredPrimaryAndOptionalDetails() throws Exception {
        String schema = "$.paths['/api/admin/products'].post.requestBody.content['multipart/form-data'].schema";
        mvc.perform(MockMvcRequestBuilders.get("/v3/api-docs").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath(schema + ".required").value(hasItem("image")))
                .andExpect(jsonPath(schema + ".required").value(org.hamcrest.Matchers.not(hasItem("detailImages"))))
                .andExpect(jsonPath(schema + ".properties.detailImages.maxItems").value(9));
    }

    @Test
    void adminImageCreateAndUpdateSyncsGalleryAndPrioritizesThumbnail() {
        CreateProductRequest createReq = new CreateProductRequest();
        createReq.setCategoryId(subCategory.getCategoryId());
        createReq.setName("테스트 알루미늄 하우징");
        createReq.setBasePrice(150000);
        createReq.setStockQuantity(5);
        createReq.setDescription("초기 설명");

        var created = adminProductService.createProduct(createReq, "http://localhost:8080/uploads/products/first.jpg");
        Product product = productRepository.findById(created.productId()).orElseThrow();

        // 서브 갤러리 이미지 추가 후 대표 이미지 교체 시 0번만 갱신되고 기존 서브 이미지는 유지되어야 함
        ProductImage sub = new ProductImage();
        sub.setProduct(product);
        sub.setImageUrl("http://localhost:8080/uploads/products/sub.jpg");
        sub.setDisplayOrder(1);
        productImageRepository.save(sub);

        UpdateProductRequest updateReq = new UpdateProductRequest();
        updateReq.setName("테스트 알루미늄 하우징");
        adminProductService.updateProduct(created.productId(), updateReq, "http://localhost:8080/uploads/products/updated.jpg");

        List<ProductImage> synced = productImageRepository.findByProduct_ProductIdOrderByDisplayOrderAsc(created.productId());
        assertThat(synced).hasSize(2);
        assertThat(synced.get(0).getImageUrl()).isEqualTo("http://localhost:8080/uploads/products/updated.jpg");
        assertThat(synced.get(1).getImageUrl()).isEqualTo("http://localhost:8080/uploads/products/sub.jpg");

        var detail = productService.getProductById(created.productId());
        assertThat(detail.getGalleryImages()).containsExactly(
                "http://localhost:8080/uploads/products/updated.jpg",
                "http://localhost:8080/uploads/products/sub.jpg"
        );
    }

    @Test
    void productDtoPrioritizesUpdatedThumbnailEvenIfGalleryDiffers() {
        LocalDateTime now = LocalDateTime.now();
        Product p = new Product();
        p.setCategory(subCategory);
        p.setName("직접 썸네일 변경 테스트");
        p.setBasePrice(100000);
        p.setStockQuantity(3);
        p.setThumbnailUrl("http://localhost:8080/uploads/products/new-thumb.jpg");
        p.setActive(true);
        p.setDeleted(false);
        p.setCreatedAt(now);
        p.setUpdatedAt(now);
        p = productRepository.save(p);

        ProductImage oldPrimary = new ProductImage();
        oldPrimary.setProduct(p);
        oldPrimary.setImageUrl("https://example.com/old-primary.jpg");
        oldPrimary.setDisplayOrder(0);
        productImageRepository.save(oldPrimary);

        var detail = productService.getProductById(p.getProductId());
        assertThat(detail.getGalleryImages()).containsExactly(
                "http://localhost:8080/uploads/products/new-thumb.jpg",
                "https://example.com/old-primary.jpg"
        );
    }

    @Test
    void rejectsProductDescriptionExceeding300CharsOnCreateAndUpdate() throws Exception {
        String tooLong = "가".repeat(301);

        MockMultipartFile createPart = new MockMultipartFile(
                "product",
                "",
                MediaType.APPLICATION_JSON_VALUE,
                ("{\"categoryId\":\"housing-alu\",\"name\":\"길이 테스트\",\"basePrice\":10000,\"stockQuantity\":5,\"description\":\""
                        + tooLong + "\"}").getBytes(StandardCharsets.UTF_8)
        );
        mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products")
                        .file(createPart)
                        .cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        CreateProductRequest validReq = new CreateProductRequest();
        validReq.setCategoryId(subCategory.getCategoryId());
        validReq.setName("정상 길이 상품");
        validReq.setBasePrice(10000);
        validReq.setStockQuantity(5);
        validReq.setDescription("정상 설명");
        var created = adminProductService.createProduct(validReq, null);

        MockMultipartFile updatePart = new MockMultipartFile(
                "product",
                "",
                MediaType.APPLICATION_JSON_VALUE,
                ("{\"description\":\"" + tooLong + "\"}").getBytes(StandardCharsets.UTF_8)
        );
        mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products/" + created.productId())
                        .file(updatePart)
                        .with(request -> {
                            request.setMethod("PATCH");
                            return request;
                        })
                        .cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateProductAddsDeletesAndReordersDetailImages() throws Exception {
        CreateProductRequest createReq = new CreateProductRequest();
        createReq.setCategoryId(subCategory.getCategoryId());
        createReq.setName("서브 갤러리 수정 테스트");
        createReq.setBasePrice(120000);
        createReq.setStockQuantity(5);
        var created = adminProductService.createProduct(
                createReq,
                "http://localhost:8080/uploads/products/primary.jpg",
                List.of(
                        "http://localhost:8080/uploads/products/detail-1.jpg",
                        "http://localhost:8080/uploads/products/detail-2.jpg"
                )
        );
        assertThat(created.detailImages()).hasSize(2);
        int firstDetailId = created.detailImages().get(0).imageId();

        doReturn("http://localhost:8080/uploads/products/detail-3.jpg")
                .doReturn("http://localhost:8080/uploads/products/detail-4.jpg")
                .when(storage).store(any());

        String updateJson = "{\"name\":\"서브 갤러리 수정 테스트\",\"deleteDetailImageIds\":[" + firstDetailId + "]}";
        var request = MockMvcRequestBuilders.multipart("/api/admin/products/" + created.productId())
                .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE, updateJson.getBytes(StandardCharsets.UTF_8)))
                .file(new MockMultipartFile("detailImages", "detail-3.jpg", "image/jpeg", new byte[]{1, 2, 3}))
                .file(new MockMultipartFile("detailImages", "detail-4.jpg", "image/jpeg", new byte[]{4, 5, 6}))
                .with(req -> {
                    req.setMethod("PATCH");
                    return req;
                })
                .cookie(adminCookie);

        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.detailImages.length()").value(3))
                .andExpect(jsonPath("$.data.detailImages[0].imageUrl").value("http://localhost:8080/uploads/products/detail-2.jpg"))
                .andExpect(jsonPath("$.data.detailImages[0].displayOrder").value(1))
                .andExpect(jsonPath("$.data.detailImages[1].imageUrl").value("http://localhost:8080/uploads/products/detail-3.jpg"))
                .andExpect(jsonPath("$.data.detailImages[1].displayOrder").value(2))
                .andExpect(jsonPath("$.data.detailImages[2].imageUrl").value("http://localhost:8080/uploads/products/detail-4.jpg"))
                .andExpect(jsonPath("$.data.detailImages[2].displayOrder").value(3));

        var detail = productService.getProductById(created.productId());
        assertThat(detail.getGalleryImages()).containsExactly(
                "http://localhost:8080/uploads/products/primary.jpg",
                "http://localhost:8080/uploads/products/detail-2.jpg",
                "http://localhost:8080/uploads/products/detail-3.jpg",
                "http://localhost:8080/uploads/products/detail-4.jpg"
        );
    }

    @Test
    void rejectsInvalidDetailImageUpdateBeforeStoring() throws Exception {
        CreateProductRequest createReq = new CreateProductRequest();
        createReq.setCategoryId(subCategory.getCategoryId());
        createReq.setName("서브 갤러리 검증 테스트");
        createReq.setBasePrice(90000);
        createReq.setStockQuantity(2);
        var created = adminProductService.createProduct(
                createReq,
                "http://localhost:8080/uploads/products/primary.jpg",
                List.of(
                        "http://localhost:8080/uploads/products/d1.jpg",
                        "http://localhost:8080/uploads/products/d2.jpg"
                )
        );
        int primaryImageId = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(created.productId())
                .getFirst()
                .getImageId();

        // 1) 대표 이미지 ID를 deleteDetailImageIds로 삭제 시도 시 거절 + 저장 미호출
        mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products/" + created.productId())
                        .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE,
                                ("{\"deleteDetailImageIds\":[" + primaryImageId + "]}").getBytes(StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("detailImages", "d3.jpg", "image/jpeg", new byte[]{1}))
                        .with(req -> {
                            req.setMethod("PATCH");
                            return req;
                        })
                        .cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("대표 이미지는 삭제할 수 없습니다")));

        // 2) 기존 2장 + 신규 8장 = 상세 10장(총 11장) 초과 시 거절 + 저장 미호출
        var exceedReq = MockMvcRequestBuilders.multipart("/api/admin/products/" + created.productId())
                .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE, "{}".getBytes(StandardCharsets.UTF_8)));
        for (int i = 0; i < 8; i++) {
            exceedReq.file(new MockMultipartFile("detailImages", "add-" + i + ".jpg", "image/jpeg", new byte[]{1}));
        }
        exceedReq.with(req -> {
            req.setMethod("PATCH");
            return req;
        }).cookie(adminCookie);

        mvc.perform(exceedReq)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("최대 10장")));

        verify(storage, never()).store(any());
    }

    @Test
    void supportsDetailImageRolesOnCreateAndUpdateWithoutReupload() throws Exception {
        String createPayload = """
                {
                  "categoryId": "%s",
                  "name": "역할 기반 키캡 테스트",
                  "basePrice": 49000,
                  "stockQuantity": 10,
                  "detailImageRoles": ["DEFAULT", "MOUNTED_PREVIEW"]
                }
                """.formatted(subCategory.getCategoryId());

        doReturn(
                "http://localhost:8080/uploads/products/primary-role.jpg",
                "http://localhost:8080/uploads/products/detail-default.jpg",
                "http://localhost:8080/uploads/products/detail-mounted.jpg",
                "http://localhost:8080/uploads/products/detail-added-mounted.jpg"
        ).when(storage).store(any());

        String createResponse = mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products")
                        .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE,
                                createPayload.getBytes(StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("image", "primary.jpg", "image/jpeg", new byte[]{1}))
                        .file(new MockMultipartFile("detailImages", "d1.jpg", "image/jpeg", new byte[]{1}))
                        .file(new MockMultipartFile("detailImages", "d2.jpg", "image/jpeg", new byte[]{1}))
                        .cookie(adminCookie))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.detailImages[0].imageRole").value("DEFAULT"))
                .andExpect(jsonPath("$.data.detailImages[1].imageRole").value("MOUNTED_PREVIEW"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        int productId = com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                .readTree(createResponse).path("data").path("productId").asInt();
        int firstDetailId = com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                .readTree(createResponse).path("data").path("detailImages").get(0).path("imageId").asInt();

        // 파일 재업로드 없이 기존 상세 이미지(firstDetailId) 역할 변경 + 새 이미지 역할 지정 추가
        String updatePayload = """
                {
                  "detailImageRoles": {"%d": "MOUNTED_PREVIEW"},
                  "newDetailImageRoles": ["MOUNTED_PREVIEW"]
                }
                """.formatted(firstDetailId);

        mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products/" + productId)
                        .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE,
                                updatePayload.getBytes(StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("detailImages", "d3.jpg", "image/jpeg", new byte[]{1}))
                        .with(req -> {
                            req.setMethod("PATCH");
                            return req;
                        })
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.detailImages[0].imageRole").value("MOUNTED_PREVIEW"))
                .andExpect(jsonPath("$.data.detailImages[1].imageRole").value("MOUNTED_PREVIEW"))
                .andExpect(jsonPath("$.data.detailImages[2].imageRole").value("MOUNTED_PREVIEW"));

        var storefrontDto = productService.getProductById(productId);
        assertThat(storefrontDto.getImages()).hasSize(4);
        assertThat(storefrontDto.getImages().get(0).getImageRole()).isEqualTo("DEFAULT");
        assertThat(storefrontDto.getImages().get(1).getImageRole()).isEqualTo("MOUNTED_PREVIEW");
        assertThat(storefrontDto.getImages().get(2).getImageRole()).isEqualTo("MOUNTED_PREVIEW");
        assertThat(storefrontDto.getImages().get(3).getImageRole()).isEqualTo("MOUNTED_PREVIEW");
    }

    @Test
    void rejectsUnknownImageRoleBeforeStoringFile() throws Exception {
        String invalidPayload = """
                {
                  "categoryId": "%s",
                  "name": "잘못된 역할 테스트",
                  "basePrice": 49000,
                  "stockQuantity": 10,
                  "detailImageRoles": ["UNKNOWN_ROLE"]
                }
                """.formatted(subCategory.getCategoryId());

        mvc.perform(MockMvcRequestBuilders.multipart("/api/admin/products")
                        .file(new MockMultipartFile("product", "", MediaType.APPLICATION_JSON_VALUE,
                                invalidPayload.getBytes(StandardCharsets.UTF_8)))
                        .file(new MockMultipartFile("image", "primary.jpg", "image/jpeg", new byte[]{1}))
                        .file(new MockMultipartFile("detailImages", "d1.jpg", "image/jpeg", new byte[]{1}))
                        .cookie(adminCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("지원하지 않는 이미지 역할")));

        verify(storage, never()).store(any());
    }
}
