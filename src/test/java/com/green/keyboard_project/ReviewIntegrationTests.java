package com.green.keyboard_project;

import com.green.keyboard_project.entity.*;
import com.green.keyboard_project.repository.*;
import com.green.keyboard_project.repository.orders.OrderDeliveryRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.repository.payment.PaymentRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.service.email.ResendEmailService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review_integration_test;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE",
        "spring.config.import="
})
class ReviewIntegrationTests {

    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final byte[] PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
            0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52
    };

    @TempDir
    static Path tempUploadRoot;

    @DynamicPropertySource
    static void overrideUploadPaths(DynamicPropertyRegistry registry) {
        registry.add("app.upload.directory", () -> tempUploadRoot.resolve("products").toString());
        registry.add("app.upload.custom-keycap-directory", () -> tempUploadRoot.resolve("custom-keycaps").toString());
        registry.add("app.upload.review-directory", () -> tempUploadRoot.resolve("reviews").toString());
    }

    @Autowired WebApplicationContext context;
    @Autowired JwtTokenProvider jwt;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired ProductRepository products;
    @Autowired ManualBuildRepository manualBuilds;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository orderItems;
    @Autowired OrderDeliveryRepository deliveries;
    @Autowired PaymentRepository payments;
    @Autowired RefundRepository refunds;
    @Autowired ReviewRepository reviews;
    @Autowired ReviewImageRepository reviewImages;
    @MockitoBean ResendEmailService mail;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private MockMvc mvc;
    private Category housingCategory;
    private Category keycapCategory;

    @BeforeEach
    void setUp() throws Exception {
        Path reviewDir = tempUploadRoot.resolve("reviews");
        Files.createDirectories(reviewDir);
        try (var stream = Files.list(reviewDir)) {
            for (Path existing : stream.toList()) {
                Files.deleteIfExists(existing);
            }
        }
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .defaultRequest(CsrfTestSupport.withCsrf())
                .build();

        housingCategory = categories.findById("housing").orElseGet(() ->
                categories.saveAndFlush(new Category("housing", null, "하우징", 1)));
        Category keycapsRoot = categories.findById("keycaps").orElseGet(() ->
                categories.saveAndFlush(new Category("keycaps", null, "키캡", 4)));
        keycapCategory = categories.findById("keycap-custom").orElseGet(() ->
                categories.saveAndFlush(new Category("keycap-custom", keycapsRoot, "커스텀 키캡", 19)));
    }

    @Test
    void uploadCreateEditOnceDeleteAndBlockRewriteFlow() throws Exception {
        User owner = createUser("홍길동");
        User other = createUser("김철수");
        Cookie ownerCookie = authCookie(owner);
        Cookie otherCookie = authCookie(other);

        Product keyboard = createProduct(housingCategory, "모노 알루미늄 하우징");
        Product customKeycap = createProduct(keycapCategory, "커스텀 풀 컬러 키캡 (R4)");
        ManualBuild manualBuild = createManualBuild(owner, "내 수동 빌드");

        Order confirmedOrder = createOrder(owner, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(1));
        OrderItem productItem = createProductOrderItem(confirmedOrder, keyboard, null, 120_000, 1);
        OrderItem keycapItem = createProductOrderItem(confirmedOrder, customKeycap, "{\"keySize\":\"1u\",\"previewImageUrl\":\"/uploads/custom-keycaps/p.png\"}", 3_500, 1);
        OrderItem buildItem = createBuildOrderItem(confirmedOrder, manualBuild, 240_000);

        Order unconfirmedOrder = createOrder(owner, Order.OrderStatusType.ORDERED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(1));
        OrderItem unconfirmedItem = createProductOrderItem(unconfirmedOrder, keyboard, null, 120_000, 1);

        // 비로그인 이미지 업로드 거부 (401)
        mvc.perform(multipart("/api/reviews/images")
                        .file(new MockMultipartFile("image", "photo.png", "image/png", PNG_BYTES)))
                .andExpect(status().isUnauthorized());

        // 잘못된 파일 시그니처 거부 (400)
        mvc.perform(multipart("/api/reviews/images")
                        .file(new MockMultipartFile("image", "fake.png", "image/png", "not-a-png".getBytes()))
                        .cookie(ownerCookie))
                .andExpect(status().isBadRequest());

        // 정상 PNG 2장 업로드 후 1장은 고아 이미지 삭제로 제거
        String firstImageUrl = uploadPng(ownerCookie, "first.png");
        String orphanImageUrl = uploadPng(ownerCookie, "orphan.png");
        assertThat(reviewDirFileCount()).isEqualTo(2);

        mvc.perform(delete("/api/reviews/images")
                        .param("imageUrl", orphanImageUrl)
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
        assertThat(reviewDirFileCount()).isEqualTo(1);

        // 구매 미확정 주문(ORDERED)은 리뷰 작성 불가 (400)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":5,"content":"확정 전 작성 시도"}
                                """.formatted(unconfirmedItem.getOrderItemId())))
                .andExpect(status().isBadRequest());

        // 수동/자동 빌드 품목은 리뷰 작성 불가 (400)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":5,"content":"빌드 상품 리뷰 시도"}
                                """.formatted(buildItem.getOrderItemId())))
                .andExpect(status().isBadRequest());

        // 타인 주문 상품 작성 불가 (403)
        mvc.perform(post("/api/reviews")
                        .cookie(otherCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":5,"content":"타인 리뷰 시도"}
                                """.formatted(productItem.getOrderItemId())))
                .andExpect(status().isForbidden());

        // 작성 전 주문별 리뷰 요약 API 검증 (단품 1 + 커스텀키캡 1 = WRITABLE 2, 빌드 1)
        mvc.perform(get("/api/reviews/orders/summary").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].orderNumber").value(confirmedOrder.getOrderNumber()))
                .andExpect(jsonPath("$.data[0].status").value("WRITABLE"))
                .andExpect(jsonPath("$.data[0].writableCount").value(2))
                .andExpect(jsonPath("$.data[0].writtenCount").value(0))
                .andExpect(jsonPath("$.data[0].deletedCount").value(0))
                .andExpect(jsonPath("$.data[0].buildOnlyCount").value(1));

        // 단품 정상 리뷰 작성 (201) + 첨부 이미지 정적 서빙 확인
        MvcResult createResult = mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                productItem.getOrderItemId(), 5, "타건감이 아주 단단합니다.", List.of(firstImageUrl)
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.rating").value(5))
                .andExpect(jsonPath("$.data.edited").value(false))
                .andExpect(jsonPath("$.data.canEdit").value(true))
                .andExpect(jsonPath("$.data.images.length()").value(1))
                .andReturn();

        int reviewId = mapper.readTree(createResult.getResponse().getContentAsString())
                .path("data").path("reviewId").intValue();

        // 작성 직후 주문 상세·요약 API에 즉시 WRITTEN / PARTIAL_WRITTEN 반영 검증 (수정 전에도 작성 버튼 제거)
        mvc.perform(get("/api/reviews/orders/{orderNumber}", confirmedOrder.getOrderNumber())
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("WRITTEN"))
                .andExpect(jsonPath("$.data.items[0].writable").value(false))
                .andExpect(jsonPath("$.data.items[0].review.canEdit").value(true))
                .andExpect(jsonPath("$.data.items[1].status").value("WRITABLE"))
                .andExpect(jsonPath("$.data.items[1].writable").value(true));

        mvc.perform(get("/api/reviews/orders/summary").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("PARTIAL_WRITTEN"))
                .andExpect(jsonPath("$.data[0].writableCount").value(1))
                .andExpect(jsonPath("$.data[0].writtenCount").value(1));

        String firstPath = firstImageUrl.replace("http://localhost:8080", "");
        mvc.perform(get(firstPath))
                .andExpect(status().isOk());

        // 이미 리뷰에 연결된 이미지는 /api/reviews/images 삭제로 지워지지 않음
        mvc.perform(delete("/api/reviews/images")
                        .param("imageUrl", firstImageUrl)
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(false));

        // 동일 order_item_id 중복 작성 차단 (409)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":4,"content":"중복 리뷰"}
                                """.formatted(productItem.getOrderItemId())))
                .andExpect(status().isConflict());

        // 커스텀 키캡은 리뷰 작성 가능 (customKeycap=true) -> 전체 작성 완료 요약(ALL_WRITTEN) 확인
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":4,"content":"인쇄 색감이 선명해요."}
                                """.formatted(keycapItem.getOrderItemId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.customKeycap").value(true));

        mvc.perform(get("/api/reviews/orders/summary").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("ALL_WRITTEN"))
                .andExpect(jsonPath("$.data[0].writableCount").value(0))
                .andExpect(jsonPath("$.data[0].writtenCount").value(2));

        // 수정 시 별점 변경 시도 차단 (400)
        mvc.perform(patch("/api/reviews/{reviewId}", reviewId)
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rating":1,"content":"별점 바꾸기 시도"}
                                """))
                .andExpect(status().isBadRequest());

        // 타인 수정 차단 (403)
        mvc.perform(patch("/api/reviews/{reviewId}", reviewId)
                        .cookie(otherCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"content":"남의 리뷰 수정"}
                                """))
                .andExpect(status().isForbidden());

        // 24시간 이내 최초 1회 내용·이미지 교체 수정 허용 (200) -> editCount=1, canEdit=false, 기존 파일 삭제
        String secondImageUrl = uploadPng(ownerCookie, "second.png");
        mvc.perform(patch("/api/reviews/{reviewId}", reviewId)
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new UpdatePayload(
                                5, "수정된 리뷰 내용입니다.", List.of(secondImageUrl)
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.edited").value(true))
                .andExpect(jsonPath("$.data.editCount").value(1))
                .andExpect(jsonPath("$.data.canEdit").value(false))
                .andExpect(jsonPath("$.data.rating").value(5))
                .andExpect(jsonPath("$.data.content").value("수정된 리뷰 내용입니다."))
                .andExpect(jsonPath("$.data.images[0].imageUrl").value(secondImageUrl));

        // 교체된 기존 이미지(firstImageUrl)가 물리 파일에서 삭제되고 새 이미지만 남았는지 검증
        String firstFilename = firstPath.substring(firstPath.lastIndexOf('/') + 1);
        String secondPath = secondImageUrl.replace("http://localhost:8080", "");
        assertThat(reviewDirFileCount()).isEqualTo(1);
        assertThat(Files.notExists(tempUploadRoot.resolve("reviews").resolve(firstFilename))).isTrue();
        mvc.perform(get(secondPath)).andExpect(status().isOk());

        // 포토리뷰 필터 조회 및 내 리뷰 조회 API 검증
        mvc.perform(get("/api/products/{productId}/reviews", keyboard.getProductId())
                        .param("photoOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.photoReviewCount").value(1))
                .andExpect(jsonPath("$.data.reviews.length()").value(1));

        mvc.perform(get("/api/reviews/me").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.reviews[0].authorName").value("홍길동"));

        // 2회째 수정 시도 차단 (400)
        mvc.perform(patch("/api/reviews/{reviewId}", reviewId)
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"content":"두 번째 수정 시도"}
                                """))
                .andExpect(status().isBadRequest());

        // 주문별 리뷰 상태 확인 API 검증 (단품 WRITTEN+canEdit=false, 커스텀키캡 WRITTEN, 빌드 NOT_ELIGIBLE_BUILD)
        mvc.perform(get("/api/reviews/orders/{orderNumber}", confirmedOrder.getOrderNumber())
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.confirmed").value(true))
                .andExpect(jsonPath("$.data.items.length()").value(3))
                .andExpect(jsonPath("$.data.items[0].status").value("WRITTEN"))
                .andExpect(jsonPath("$.data.items[0].writable").value(false))
                .andExpect(jsonPath("$.data.items[0].review.edited").value(true))
                .andExpect(jsonPath("$.data.items[0].review.canEdit").value(false))
                .andExpect(jsonPath("$.data.items[1].status").value("WRITTEN"))
                .andExpect(jsonPath("$.data.items[2].status").value("NOT_ELIGIBLE_BUILD"));

        // 소프트 삭제 후 노출 목록 제거 + 첨부 이미지 파일 정리 + 재작성 차단 (409)
        mvc.perform(delete("/api/reviews/{reviewId}", reviewId)
                        .cookie(ownerCookie))
                .andExpect(status().isOk());

        assertThat(reviewDirFileCount()).isZero();
        assertThat(reviews.findById(reviewId).orElseThrow().getDeletedAt()).isNotNull();

        mvc.perform(get("/api/products/{productId}/reviews", keyboard.getProductId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCount").value(0));

        mvc.perform(get("/api/reviews/orders/{orderNumber}", confirmedOrder.getOrderNumber())
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("DELETED"))
                .andExpect(jsonPath("$.data.items[0].writable").value(false));

        mvc.perform(get("/api/reviews/orders/summary").cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("ALL_WRITTEN"))
                .andExpect(jsonPath("$.data[0].writableCount").value(0))
                .andExpect(jsonPath("$.data[0].writtenCount").value(1))
                .andExpect(jsonPath("$.data[0].deletedCount").value(1));

        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":5,"content":"삭제 후 재작성 시도"}
                                """.formatted(productItem.getOrderItemId())))
                .andExpect(status().isConflict());
    }

    @Test
    void editBlockedAfter24HoursAndProductSummaryMasksAuthors() throws Exception {
        User buyerA = createUser("김민수");
        User buyerB = createUser("이산");
        User buyerC = createUser("탈퇴예정");
        Cookie cookieA = authCookie(buyerA);

        Product keyboard = createProduct(housingCategory, "테스트 키보드");
        Order orderA = createOrder(buyerA, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem itemA = createProductOrderItem(orderA, keyboard, null, 100_000, 1);

        Order orderB = createOrder(buyerB, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem itemB = createProductOrderItem(orderB, keyboard, null, 100_000, 1);

        Order orderC = createOrder(buyerC, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem itemC = createProductOrderItem(orderC, keyboard, null, 100_000, 1);

        // 25시간 전 작성된 리뷰(수정 횟수 0회)는 수정 불가
        Review expiredReview = saveReviewFixture(keyboard, buyerA, itemA, 5, "하루 지난 리뷰", now().minusHours(25));
        saveReviewFixture(keyboard, buyerB, itemB, 3, "무난한 키보드", now().minusHours(2));
        saveReviewFixture(keyboard, buyerC, itemC, 4, "탈퇴 전 작성 리뷰", now().minusHours(1));

        buyerC.setDeleted(true);
        buyerC.setDeletedAt(now());
        users.saveAndFlush(buyerC);

        // 작성 가능 목록에는 이미 작성한 itemA가 포함되지 않아야 함 (별도 미작성 확정 상품만 포함)
        Order writableOrder = createOrder(buyerA, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now());
        OrderItem writableItem = createProductOrderItem(writableOrder, keyboard, null, 100_000, 1);

        mvc.perform(get("/api/reviews/writable").cookie(cookieA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].orderItemId").value(writableItem.getOrderItemId()));

        mvc.perform(patch("/api/reviews/{reviewId}", expiredReview.getReviewId())
                        .cookie(cookieA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"content":"24시간 지난 수정 시도"}
                                """))
                .andExpect(status().isBadRequest());

        // 공개 상품 리뷰 조회: 평균 (5+3+4)/3 = 4.0, 작성자 마스킹, rating_desc 정렬 확인
        mvc.perform(get("/api/products/{productId}/reviews", keyboard.getProductId())
                        .param("sort", "rating_desc")
                        .cookie(cookieA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCount").value(3))
                .andExpect(jsonPath("$.data.averageRating").value(4.0))
                .andExpect(jsonPath("$.data.ratingCounts['5']").value(1))
                .andExpect(jsonPath("$.data.ratingCounts['4']").value(1))
                .andExpect(jsonPath("$.data.ratingCounts['3']").value(1))
                .andExpect(jsonPath("$.data.reviews[0].authorName").value("김*수"))
                .andExpect(jsonPath("$.data.reviews[0].mine").value(true))
                .andExpect(jsonPath("$.data.reviews[0].orderItemId").value(itemA.getOrderItemId()))
                .andExpect(jsonPath("$.data.reviews[0].orderNumber").value(orderA.getOrderNumber()))
                .andExpect(jsonPath("$.data.reviews[0].canEdit").value(false))
                .andExpect(jsonPath("$.data.reviews[1].authorName").value("탈퇴한 회원"))
                .andExpect(jsonPath("$.data.reviews[1].orderItemId").value(nullValue()))
                .andExpect(jsonPath("$.data.reviews[1].orderNumber").value(nullValue()))
                .andExpect(jsonPath("$.data.reviews[2].authorName").value("이*"))
                .andExpect(jsonPath("$.data.reviews[2].orderItemId").value(nullValue()))
                .andExpect(jsonPath("$.data.reviews[2].orderNumber").value(nullValue()));

        // 비로그인 공개 목록 조회에서는 모든 리뷰의 주문 식별자(orderItemId, orderNumber)를 노출하지 않는다
        mvc.perform(get("/api/products/{productId}/reviews", keyboard.getProductId())
                        .param("sort", "rating_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviews[0].mine").value(false))
                .andExpect(jsonPath("$.data.reviews[0].orderItemId").value(nullValue()))
                .andExpect(jsonPath("$.data.reviews[0].orderNumber").value(nullValue()));
    }

    @Test
    void rejectsTooManyImagesAndRefundedOrders() throws Exception {
        User owner = createUser("박영희");
        Cookie ownerCookie = authCookie(owner);
        Product product = createProduct(housingCategory, "검수용 하우징");

        // 사진 6장 첨부 시도 차단
        Order confirmedOrder = createOrder(owner, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(1));
        OrderItem item = createProductOrderItem(confirmedOrder, product, null, 80_000, 1);

        List<String> sixUrls = List.of(
                uploadPng(ownerCookie, "1.png"),
                uploadPng(ownerCookie, "2.png"),
                uploadPng(ownerCookie, "3.png"),
                uploadPng(ownerCookie, "4.png"),
                uploadPng(ownerCookie, "5.png"),
                uploadPng(ownerCookie, "6.png")
        );

        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                item.getOrderItemId(), 5, "리뷰 이미지 여섯 장 첨부 제한 테스트입니다.", sixUrls
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("리뷰 이미지는 최대 5장까지 첨부할 수 있습니다."));

        // 차단성 환불(REQUESTED)이 걸린 경우 작성 차단
        Order refundedOrder = createOrder(owner, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(1));
        OrderItem refundedItem = createProductOrderItem(refundedOrder, product, null, 80_000, 1);
        Payment payment = payments.findByOrder_OrderId(refundedOrder.getOrderId()).orElseThrow();

        Refund refund = new Refund();
        refund.setPayment(payment);
        refund.setAmount(80_000);
        refund.setRequestType(Refund.RequestType.RETURN);
        refund.setReturnReasonType(Refund.ReturnReasonType.CHANGE_OF_MIND);
        refund.setReason("반품 요청");
        refund.setStatus(Refund.RefundStatusType.REQUESTED);
        refund.setRequestedAt(now());
        refunds.saveAndFlush(refund);

        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId":%d,"rating":5,"content":"환불 주문 리뷰 시도"}
                                """.formatted(refundedItem.getOrderItemId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsReusingAnotherReviewsImageUrlAndPreservesOriginalFile() throws Exception {
        User owner = createUser("원작성자");
        User attacker = createUser("타인시도자");
        Cookie ownerCookie = authCookie(owner);
        Cookie attackerCookie = authCookie(attacker);
        Product product = createProduct(housingCategory, "공용 이미지 검증 하우징");

        Order ownerOrder = createOrder(owner, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem ownerItem = createProductOrderItem(ownerOrder, product, null, 90_000, 1);

        Order attackerOrder = createOrder(attacker, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem attackerItem = createProductOrderItem(attackerOrder, product, null, 90_000, 1);

        String ownerImageUrl = uploadPng(ownerCookie, "owner.png");
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                ownerItem.getOrderItemId(), 5, "직접 업로드한 사진으로 작성한 정상 리뷰입니다.", List.of(ownerImageUrl)
                        ))))
                .andExpect(status().isCreated());

        // 타인이 공개된 이미지 URL을 도용해 신규 리뷰 작성 시도 -> 400 차단
        mvc.perform(post("/api/reviews")
                        .cookie(attackerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                attackerItem.getOrderItemId(), 5, "타인 리뷰 이미지 URL 도용 작성 시도입니다.", List.of(ownerImageUrl)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이미 다른 리뷰에서 사용 중인 이미지입니다."));

        // 이미지 없이 정상 작성 후 수정 요청으로 타인 이미지 URL 도용 시도 -> 400 차단
        MvcResult attackerRes = mvc.perform(post("/api/reviews")
                        .cookie(attackerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                attackerItem.getOrderItemId(), 4, "이미지 없이 먼저 등록하는 비교용 리뷰입니다.", List.of()
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        int attackerReviewId = mapper.readTree(attackerRes.getResponse().getContentAsString())
                .path("data").path("reviewId").asInt();

        mvc.perform(patch("/api/reviews/{reviewId}", attackerReviewId)
                        .cookie(attackerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new UpdatePayload(
                                4, "수정 요청으로 타인 이미지 도용을 시도합니다.", List.of(ownerImageUrl)
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이미 다른 리뷰에서 사용 중인 이미지입니다."));

        // 도용 시도자의 리뷰 삭제 후에도 원작성자의 이미지 파일과 조회가 정상 유지되는지 검증
        mvc.perform(delete("/api/reviews/{reviewId}", attackerReviewId)
                        .cookie(attackerCookie))
                .andExpect(status().isOk());

        assertThat(reviewDirFileCount()).isEqualTo(1);
        String ownerImagePath = ownerImageUrl.replace("http://localhost:8080", "");
        mvc.perform(get(ownerImagePath)).andExpect(status().isOk());
    }

    @Test
    void rejectsDeletingOrAttachingAnotherUsersUnreferencedTempImage() throws Exception {
        User owner = createUser("임시업로더");
        User attacker = createUser("임시탈취자");
        Cookie ownerCookie = authCookie(owner);
        Cookie attackerCookie = authCookie(attacker);
        Product product = createProduct(housingCategory, "임시 이미지 검증 하우징");

        Order attackerOrder = createOrder(attacker, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(2));
        OrderItem attackerItem = createProductOrderItem(attackerOrder, product, null, 90_000, 1);

        String tempImageUrl = uploadPng(ownerCookie, "temp-only.png");
        assertThat(reviewDirFileCount()).isEqualTo(1);

        // 타인이 미참조 임시 리뷰 이미지 삭제 시도 -> 403 차단, 파일 보존
        mvc.perform(delete("/api/reviews/images")
                        .param("imageUrl", tempImageUrl)
                        .cookie(attackerCookie))
                .andExpect(status().isForbidden());
        assertThat(reviewDirFileCount()).isEqualTo(1);

        // 타인이 미참조 임시 리뷰 이미지를 자기 리뷰에 첨부 시도 -> 403 차단
        mvc.perform(post("/api/reviews")
                        .cookie(attackerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                attackerItem.getOrderItemId(), 5, "타인이 올린 임시 사진을 내 리뷰에 첨부 시도합니다.", List.of(tempImageUrl)
                        ))))
                .andExpect(status().isForbidden());
        assertThat(reviewDirFileCount()).isEqualTo(1);

        // 원작성자는 정상 삭제 가능
        mvc.perform(delete("/api/reviews/images")
                        .param("imageUrl", tempImageUrl)
                        .cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
        assertThat(reviewDirFileCount()).isZero();
    }

    @Test
    void enforcesContentLengthRangeAndAntiSpamNormalization() throws Exception {
        User owner = createUser("최도배방지");
        Cookie ownerCookie = authCookie(owner);
        Product product = createProduct(housingCategory, "도배 검증 하우징");
        Order order = createOrder(owner, Order.OrderStatusType.CONFIRMED, OrderDelivery.DeliveryStatusType.DELIVERED, now().minusDays(1));
        OrderItem item = createProductOrderItem(order, product, null, 95_000, 1);

        // 10자 미만 거부 (400)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                item.getOrderItemId(), 5, "좋아요", List.of()
                        ))))
                .andExpect(status().isBadRequest());

        // 동일 문자/기호 8회 이상 반복 도배 거부 (400)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                item.getOrderItemId(), 5, "타건감이 정말 좋아요ㅋㅋㅋㅋㅋㅋㅋㅋ", List.of()
                        ))))
                .andExpect(status().isBadRequest());

        // 1000자 초과 거부 (400)
        String overLimit = "가나다라마바사아자차".repeat(100) + "A";
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                item.getOrderItemId(), 5, overLimit, List.of()
                        ))))
                .andExpect(status().isBadRequest());

        // 과도한 연속 줄바꿈(3줄 이상)은 2줄로 정규화해 정상 저장 (201)
        mvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CreatePayload(
                                item.getOrderItemId(), 5, "마감이 매우 깔끔합니다.\n\n\n\n\n타건음도 정갈해요.", List.of()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.content").value("마감이 매우 깔끔합니다.\n\n타건음도 정갈해요."));
    }

    @Test
    void rejectsReviewWriteAndUploadWithoutCsrfToken() throws Exception {
        MockMvc noCsrfMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();
        User owner = createUser("씨에스알에프");
        Cookie ownerCookie = authCookie(owner);

        noCsrfMvc.perform(multipart("/api/reviews/images")
                        .file(new MockMultipartFile("image", "photo.png", "image/png", PNG_BYTES))
                        .cookie(ownerCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.code").value(com.green.keyboard_project.config.SecurityConfig.CSRF_TOKEN_INVALID));

        noCsrfMvc.perform(post("/api/reviews")
                        .cookie(ownerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemId\":1,\"rating\":5,\"content\":\"토큰 없는 리뷰 요청 테스트\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.code").value(com.green.keyboard_project.config.SecurityConfig.CSRF_TOKEN_INVALID));
    }

    private String uploadPng(Cookie cookie, String filename) throws Exception {
        MvcResult result = mvc.perform(multipart("/api/reviews/images")
                        .file(new MockMultipartFile("image", filename, "image/png", PNG_BYTES))
                        .cookie(cookie))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = mapper.readTree(result.getResponse().getContentAsString());
        return root.path("data").path("imageUrl").stringValue();
    }

    private long reviewDirFileCount() throws Exception {
        Path reviewDir = tempUploadRoot.resolve("reviews");
        if (!Files.isDirectory(reviewDir)) return 0;
        try (var stream = Files.list(reviewDir)) {
            return stream.filter(Files::isRegularFile).count();
        }
    }

    private User createUser(String name) {
        User u = new User();
        u.setEmail(("u-" + UUID.randomUUID().toString().replace("-", "")).substring(0, 18) + "@test.com");
        u.setPassword("encoded");
        u.setName(name);
        u.setPhoneNumber("01012345678");
        u.setRole(User.RoleType.USER);
        u.setDeleted(false);
        u.setCreatedAt(now());
        u.setUpdatedAt(now());
        return users.saveAndFlush(u);
    }

    private Product createProduct(Category category, String name) {
        Product p = new Product();
        p.setCategory(category);
        p.setName(name);
        p.setBasePrice(100_000);
        p.setStockQuantity(10);
        p.setThumbnailUrl("https://example.com/product.png");
        p.setActive(true);
        p.setDeleted(false);
        p.setCreatedAt(now());
        p.setUpdatedAt(now());
        return products.saveAndFlush(p);
    }

    private ManualBuild createManualBuild(User owner, String buildName) {
        ManualBuild b = new ManualBuild();
        b.setUser(owner);
        b.setBuildName(buildName);
        b.setIncludeAssembly(true);
        b.setAssemblyFee(20_000);
        b.setTotalPrice(240_000);
        b.setCreatedAt(now());
        return manualBuilds.saveAndFlush(b);
    }

    private Order createOrder(
            User owner,
            Order.OrderStatusType orderStatus,
            OrderDelivery.DeliveryStatusType deliveryStatus,
            LocalDateTime receiptConfirmedAt
    ) {
        Order order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase());
        order.setUser(owner);
        order.setOrdererName(owner.getName());
        order.setOrdererPhone("01012345678");
        order.setOrdererEmail(owner.getEmail());
        order.setOrderStatus(orderStatus);
        order.setTotalProductAmount(120_000);
        order.setCouponDiscountAmount(0);
        order.setDeliveryFee(0);
        order.setFinalPayAmount(120_000);
        order.setOrderedAt(now().minusDays(3));
        order.setCreatedAt(now().minusDays(3));
        order.setPostalCode("04524");
        order.setRoadAddress("서울 중구 세종대로");
        order.setDetailAddress("101호");
        order = orders.saveAndFlush(order);

        OrderDelivery delivery = new OrderDelivery();
        delivery.setOrder(order);
        delivery.setDeliveryStatus(deliveryStatus);
        delivery.setDeliveredAt(now().minusDays(2));
        delivery.setReceiptConfirmedAt(receiptConfirmedAt);
        deliveries.saveAndFlush(delivery);

        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setPaymentMethod(Payment.PaymentMethodType.CARD);
        payment.setPgProvider("TOSS");
        payment.setPgTid("pg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        payment.setPaymentStatus(Payment.PaymentStatusType.PAID);
        payment.setPaidAmount(120_000);
        payment.setPaidAt(now().minusDays(3));
        payments.saveAndFlush(payment);

        return order;
    }

    private OrderItem createProductOrderItem(Order order, Product product, String customDesignData, int price, int qty) {
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setProduct(product);
        item.setCustomDesignData(customDesignData);
        item.setProductNameSnapshot(product.getName());
        item.setOrderedPrice(price);
        item.setQuantity(qty);
        return orderItems.saveAndFlush(item);
    }

    private OrderItem createBuildOrderItem(Order order, ManualBuild manualBuild, int price) {
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setManualBuild(manualBuild);
        item.setProductNameSnapshot(manualBuild.getBuildName());
        item.setOrderedPrice(price);
        item.setQuantity(1);
        return orderItems.saveAndFlush(item);
    }

    private Review saveReviewFixture(Product product, User user, OrderItem item, int rating, String content, LocalDateTime createdAt) {
        Review r = new Review();
        r.setProduct(product);
        r.setUser(user);
        r.setOrderItem(item);
        r.setRating(rating);
        r.setContent(content);
        r.setEditCount(0);
        r.setCreatedAt(createdAt);
        r.setUpdatedAt(createdAt);
        return reviews.saveAndFlush(r);
    }

    private Cookie authCookie(User user) {
        return new Cookie(
                AuthCookieFactory.ACCESS_COOKIE,
                jwt.createAccessToken(user.getUserId(), user.getRole())
        );
    }

    private LocalDateTime now() {
        return LocalDateTime.now(KOREA);
    }

    private record CreatePayload(Integer orderItemId, Integer rating, String content, List<String> imageUrls) {}

    private record UpdatePayload(Integer rating, String content, List<String> imageUrls) {}
}
