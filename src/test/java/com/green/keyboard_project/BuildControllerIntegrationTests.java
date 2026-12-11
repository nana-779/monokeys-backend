package com.green.keyboard_project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.green.keyboard_project.dto.cart.CartOrderLine;
import com.green.keyboard_project.entity.CartItem;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.ManualBuild;
import com.green.keyboard_project.entity.Order;
import com.green.keyboard_project.entity.OrderItem;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductSpec;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.repository.AutoBuildRepository;
import com.green.keyboard_project.repository.cart.CartItemRepository;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ManualBuildRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ProductSpecRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.CartService;
import com.green.keyboard_project.service.email.ResendEmailService;
import jakarta.servlet.http.Cookie;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class BuildControllerIntegrationTests {

    @Autowired WebApplicationContext context;
    @Autowired CategoryRepository categoryRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductSpecRepository productSpecRepository;
    @Autowired ManualBuildRepository manualBuildRepository;
    @Autowired AutoBuildRepository autoBuildRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired CartService cartService;
    @Autowired EntityManager entityManager;
    @Autowired UserRepository userRepository;
    @MockitoBean ResendEmailService mail;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mvc;

    private Product housing87;
    private Product housing65;
    private Product pcb87Wireless;
    private Product pcb65FivePinOnly;
    private Product switchLinear5Pin;
    private Product switchTactile3Pin;
    private Product keycapPbt;
    private Product customKeycap;
    private Product soldOutKeycap;

    @BeforeEach
    void setup() {
        given(mail.isConfigured()).willReturn(true);
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf())
                .build();

        Category catHousing = saveCategory("housing", null, "하우징", 1);
        Category catPcb = saveCategory("pcb", null, "기판 (PCB)", 2);
        Category catSwitch = saveCategory("switches", null, "스위치", 3);
        Category catKeycap = saveCategory("keycaps", null, "키캡", 4);

        Category catHousingAlu = saveCategory("housing-alu", catHousing, "알루미늄", 1);
        Category catPcbWireless = saveCategory("pcb-wireless", catPcb, "유무선", 2);
        Category catPcbHotswap = saveCategory("pcb-hotswap", catPcb, "핫스왑", 3);
        Category catSwitchLinear = saveCategory("switch-linear", catSwitch, "리니어", 4);
        Category catSwitchTactile = saveCategory("switch-tactile", catSwitch, "택타일", 5);
        Category catKeycapPbt = saveCategory("keycap-pbt", catKeycap, "PBT", 6);
        Category catKeycapCustom = saveCategory("keycap-custom", catKeycap, "커스텀 풀 컬러 키캡", 7);

        customKeycap = saveProduct(catKeycapCustom, "커스텀 풀 컬러 키캡 (R1)", 2700, 999, true);
        saveSpec(customKeycap, null, null, null, null, null, null, "PBT");

        housing87 = saveProduct(catHousingAlu, "알루미늄 87 하우징", 100000, 10, true);
        saveSpec(housing87, "87", "알루미늄", null, null, null, null, null);

        housing65 = saveProduct(catHousingAlu, "알루미늄 65 하우징", 90000, 10, true);
        saveSpec(housing65, "65", "알루미늄", null, null, null, null, null);

        pcb87Wireless = saveProduct(catPcbWireless, "87 무선 기판", 50000, 10, true);
        saveSpec(pcb87Wireless, "87", null, "3핀/5핀", true, null, null, null);

        pcb65FivePinOnly = saveProduct(catPcbHotswap, "65 5핀 전용 기판", 45000, 10, true);
        saveSpec(pcb65FivePinOnly, "65", null, "5핀", false, null, null, null);

        switchLinear5Pin = saveProduct(catSwitchLinear, "리니어 5핀 스위치 90개입", 30000, 10, true);
        saveSpec(switchLinear5Pin, null, null, null, null, 5, "리니어", null);

        switchTactile3Pin = saveProduct(catSwitchTactile, "택타일 3핀 스위치 90개입", 28000, 10, true);
        saveSpec(switchTactile3Pin, null, null, null, null, 3, "택타일", null);

        keycapPbt = saveProduct(catKeycapPbt, "PBT 체리 키캡", 40000, 10, true);
        saveSpec(keycapPbt, null, null, null, null, null, null, "PBT");

        soldOutKeycap = saveProduct(catKeycapPbt, "품절 키캡", 35000, 0, true);
        saveSpec(soldOutKeycap, null, null, null, null, null, null, "PBT");
    }

    @Test
    void createManualBuildCalculatesPriceOnServer() throws Exception {
        Cookie[] cookies = signupAndLogin("builder1@example.com");

        String body = """
                {
                  "buildName": "내 첫 87 커스텀",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );

        String responseJson = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.buildType").value("MANUAL"))
                .andExpect(jsonPath("$.data.assemblyFee").value(20000))
                .andExpect(jsonPath("$.data.totalPrice").value(240000))
                .andExpect(jsonPath("$.data.items.length()").value(4))
                .andReturn().getResponse().getContentAsString();

        JsonNode data = objectMapper.readTree(responseJson).get("data");
        int buildId = data.get("buildId").asInt();

        mvc.perform(get("/api/builds/manual/" + buildId).cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildName").value("내 첫 87 커스텀"));
    }

    @Test
    void rejectIncompatibleLayoutAndUnsupportedSwitchPinAndSoldOutPart() throws Exception {
        Cookie[] cookies = signupAndLogin("builder-validate@example.com");

        // 1) 87 하우징 + 65 기판 -> 배열 불일치 400
        String layoutMismatch = """
                {
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d
                }
                """.formatted(
                housing87.getProductId(),
                pcb65FivePinOnly.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );
        mvc.perform(post("/api/builds/manual").cookie(cookies).contentType("application/json").content(layoutMismatch))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 2) 65 5핀 전용 기판 + 3핀 스위치 -> 핀 호환 불가 400
        String pinMismatch = """
                {
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d
                }
                """.formatted(
                housing65.getProductId(),
                pcb65FivePinOnly.getProductId(),
                switchTactile3Pin.getProductId(),
                keycapPbt.getProductId()
        );
        mvc.perform(post("/api/builds/manual").cookie(cookies).contentType("application/json").content(pinMismatch))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 3) 품절 키캡 선택 -> 400
        String soldOutRequest = """
                {
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                soldOutKeycap.getProductId()
        );
        mvc.perform(post("/api/builds/manual").cookie(cookies).contentType("application/json").content(soldOutRequest))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 4) keycap-custom 단품 키캡 선택 -> 400
        String customKeycapRequest = """
                {
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                customKeycap.getProductId()
        );
        mvc.perform(post("/api/builds/manual").cookie(cookies).contentType("application/json").content(customKeycapRequest))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void updateManualBuildUsesCopyOnWriteWhenReferencedByCart() throws Exception {
        Cookie[] cookies = signupAndLogin("cow@example.com");
        User user = userRepository.findByEmail("cow@example.com").orElseThrow();

        String createBody = """
                {
                  "buildName": "원본 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );

        String createdJson = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int originalBuildId = objectMapper.readTree(createdJson).get("data").get("buildId").asInt();

        // 1) 미참조 상태 수정 -> 동일 ID 유지 (copiedOnWrite = false)
        String inPlaceBody = """
                {
                  "buildName": "직접 수정된 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": false
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );
        mvc.perform(put("/api/builds/manual/" + originalBuildId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(inPlaceBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildId").value(originalBuildId))
                .andExpect(jsonPath("$.data.copiedOnWrite").value(false))
                .andExpect(jsonPath("$.data.totalPrice").value(220000));

        // 2) 장바구니에 담긴 뒤 수정 -> Copy-on-Write (새 buildId 발급, copiedOnWrite = true)
        ManualBuild original = manualBuildRepository.findById(originalBuildId).orElseThrow();
        CartItem cartItem = new CartItem();
        cartItem.setUser(user);
        cartItem.setManualBuild(original);
        cartItem.setQuantity(1);
        cartItem.setCreatedAt(LocalDateTime.now());
        cartItem.setUpdatedAt(LocalDateTime.now());
        cartItemRepository.saveAndFlush(cartItem);

        String cowBody = """
                {
                  "buildName": "복제된 새 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchTactile3Pin.getProductId(),
                keycapPbt.getProductId()
        );
        String cowJson = mvc.perform(put("/api/builds/manual/" + originalBuildId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(cowBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.copiedOnWrite").value(true))
                .andExpect(jsonPath("$.data.buildName").value("복제된 새 빌드"))
                .andExpect(jsonPath("$.data.totalPrice").value(238000))
                .andReturn().getResponse().getContentAsString();

        int clonedBuildId = objectMapper.readTree(cowJson).get("data").get("buildId").asInt();
        assertThat(clonedBuildId).isNotEqualTo(originalBuildId);
        assertThat(manualBuildRepository.findById(originalBuildId).orElseThrow().getBuildName()).isEqualTo("직접 수정된 빌드");
    }

    @Test
    void updateManualBuildReusesSameCombinationInsteadOfCopyingAgain() throws Exception {
        Cookie[] cookies = signupAndLogin("cow-reuse@example.com");
        User user = userRepository.findByEmail("cow-reuse@example.com").orElseThrow();

        // 원본 빌드를 만들고 장바구니에 담아 둠 (수정 시 Copy-on-Write 대상)
        String createdJson = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(manualBuildBody("원본 빌드", switchLinear5Pin)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int originalBuildId = objectMapper.readTree(createdJson).get("data").get("buildId").asInt();

        CartItem cartItem = new CartItem();
        cartItem.setUser(user);
        cartItem.setManualBuild(manualBuildRepository.findById(originalBuildId).orElseThrow());
        cartItem.setQuantity(1);
        cartItem.setCreatedAt(LocalDateTime.now());
        cartItem.setUpdatedAt(LocalDateTime.now());
        cartItemRepository.saveAndFlush(cartItem);

        long buildCountBefore = manualBuildRepository.count();

        // 1) 처음 보는 조합으로 수정 -> 새 빌드 1개 복사 (copiedOnWrite = true)
        String firstJson = mvc.perform(put("/api/builds/manual/" + originalBuildId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(manualBuildBody("스위치 바꾼 빌드", switchTactile3Pin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.copiedOnWrite").value(true))
                .andReturn().getResponse().getContentAsString();
        int copiedBuildId = objectMapper.readTree(firstJson).get("data").get("buildId").asInt();
        assertThat(copiedBuildId).isNotEqualTo(originalBuildId);

        // 2) 같은 수정 요청을 한 번 더 보냄 -> 새로 복사하지 않고 1)의 빌드 재사용
        mvc.perform(put("/api/builds/manual/" + originalBuildId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(manualBuildBody("스위치 바꾼 빌드", switchTactile3Pin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildId").value(copiedBuildId))
                .andExpect(jsonPath("$.data.copiedOnWrite").value(true));
        assertThat(manualBuildRepository.count()).isEqualTo(buildCountBefore + 1);

        // 3) 원본과 같은 조합으로 이름만 바꿔 수정 -> 원본 번호 그대로, 이름만 변경 (copiedOnWrite = false)
        mvc.perform(put("/api/builds/manual/" + originalBuildId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(manualBuildBody("이름만 바꾼 빌드", switchLinear5Pin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildId").value(originalBuildId))
                .andExpect(jsonPath("$.data.copiedOnWrite").value(false))
                .andExpect(jsonPath("$.data.buildName").value("이름만 바꾼 빌드"));
        assertThat(manualBuildRepository.count()).isEqualTo(buildCountBefore + 1);
        // 장바구니에 담긴 원본도 이름만 바뀌어 저장됨 (주문 내역은 주문 당시 이름 사본을 써서 영향 없음)
        assertThat(manualBuildRepository.findById(originalBuildId).orElseThrow().getBuildName()).isEqualTo("이름만 바꾼 빌드");
    }

    // 87 하우징 + 87 무선 기판 + 지정 스위치 + PBT 키캡, 조립 대행 포함 수동 빌드 요청 본문
    private String manualBuildBody(String buildName, Product switchPart) {
        return """
                {
                  "buildName": "%s",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                buildName,
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchPart.getProductId(),
                keycapPbt.getProductId()
        );
    }

    @Test
    void recommendAndSaveAutoBuildAndEnforceOwnership() throws Exception {
        Cookie[] ownerCookies = signupAndLogin("owner@example.com");
        Cookie[] otherCookies = signupAndLogin("other@example.com");

        String recommendBody = """
                {
                  "surveyLayout": "87",
                  "surveyConnectivity": "wireless",
                  "surveySound": "thock",
                  "surveyKeycap": "PBT",
                  "includeAssembly": true
                }
                """;
        mvc.perform(post("/api/builds/auto/recommend")
                        .contentType("application/json")
                        .content(recommendBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildType").value("AUTO"))
                .andExpect(jsonPath("$.data.totalPrice").value(240000));

        String saveAutoBody = """
                {
                  "buildName": "설문 추천 87",
                  "surveyLayout": "87",
                  "surveyConnectivity": "wireless",
                  "surveySound": "thock",
                  "surveyKeycap": "PBT",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );
        String savedJson = mvc.perform(post("/api/builds/auto")
                        .cookie(ownerCookies)
                        .contentType("application/json")
                        .content(saveAutoBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalPrice").value(240000))
                .andReturn().getResponse().getContentAsString();

        int autoBuildId = objectMapper.readTree(savedJson).get("data").get("buildId").asInt();
        assertThat(autoBuildRepository.findById(autoBuildId)).isPresent();

        // 비로그인 / 타인 조회 차단 확인
        mvc.perform(get("/api/builds/auto/" + autoBuildId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/builds/auto/" + autoBuildId).cookie(otherCookies))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/builds/manual").contentType("application/json").content(saveAutoBody))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/builds/auto").contentType("application/json").content(saveAutoBody))
                .andExpect(status().isUnauthorized());

        // 주인이 없는(user=null) 기존 빌드도 타인 조회·수정·장바구니 담기를 차단한다
        ManualBuild orphanBuild = new ManualBuild();
        orphanBuild.setBuildName("소유자 없는 기존 빌드");
        orphanBuild.setIncludeAssembly(true);
        orphanBuild.setAssemblyFee(20000);
        orphanBuild.setTotalPrice(240000);
        orphanBuild.setCreatedAt(LocalDateTime.now());
        orphanBuild = manualBuildRepository.saveAndFlush(orphanBuild);
        mvc.perform(get("/api/builds/manual/" + orphanBuild.getManualBuildId()).cookie(otherCookies))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/cart").cookie(otherCookies).contentType("application/json")
                        .content("{\"manualBuildId\":" + orphanBuild.getManualBuildId() + ",\"quantity\":1}"))
                .andExpect(status().isBadRequest());

        // 이미 장바구니에 남아 있던 user=null 빌드의 수량 변경과 주문 생성도 차단한다
        User otherUser = userRepository.findByEmail("other@example.com").orElseThrow();
        CartItem legacyOrphanCartItem = new CartItem();
        legacyOrphanCartItem.setUser(otherUser);
        legacyOrphanCartItem.setManualBuild(orphanBuild);
        legacyOrphanCartItem.setQuantity(1);
        legacyOrphanCartItem.setCreatedAt(LocalDateTime.now());
        legacyOrphanCartItem.setUpdatedAt(LocalDateTime.now());
        legacyOrphanCartItem = cartItemRepository.saveAndFlush(legacyOrphanCartItem);
        final int legacyOrphanCartItemId = legacyOrphanCartItem.getCartItemId();

        mvc.perform(patch("/api/cart/" + legacyOrphanCartItemId)
                        .cookie(otherCookies)
                        .contentType("application/json")
                        .content("{\"quantity\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("본인이 생성한 커스텀 빌드만 수량을 변경할 수 있습니다."));
        assertThatThrownBy(() -> cartService.resolveCartItemsForOrder(otherUser.getUserId(), List.of(legacyOrphanCartItemId)))
                .isInstanceOf(InvalidStateException.class)
                .hasMessage("본인이 생성한 커스텀 빌드만 주문할 수 있습니다.");
    }

    private Category saveCategory(String id, Category parent, String name, int order) {
        Category c = new Category(id, parent, name, order);
        return categoryRepository.save(c);
    }

    private Product saveProduct(Category category, String name, int price, int stock, boolean active) {
        Product p = new Product();
        p.setCategory(category);
        p.setName(name);
        p.setBasePrice(price);
        p.setStockQuantity(stock);
        p.setThumbnailUrl("https://example.com/" + name + ".jpg");
        p.setActive(active);
        p.setDeleted(false);
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        return productRepository.save(p);
    }

    private void saveSpec(
            Product p,
            String layout,
            String housingMaterial,
            String supportPins,
            Boolean isWireless,
            Integer switchPin,
            String switchType,
            String keycapMaterial
    ) {
        ProductSpec spec = new ProductSpec();
        spec.setProduct(p);
        spec.setLayout(layout);
        spec.setHousingMaterial(housingMaterial);
        spec.setSupportPins(supportPins);
        spec.setIsWireless(isWireless);
        spec.setSwitchPin(switchPin);
        spec.setSwitchType(switchType);
        spec.setKeycapMaterial(keycapMaterial);
        productSpecRepository.save(spec);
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
        var mapper = JsonMapper.builder().build();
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

    @Test
    void cartReturnsCustomBuildPartDetails() throws Exception {
        Cookie[] cookies = signupAndLogin("cart-parts@example.com");

        String buildBody = """
                {
                  "buildName": "상세 구성품 확인 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );

        String buildRes = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(buildBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int buildId = objectMapper.readTree(buildRes).path("data").path("buildId").asInt();

        mvc.perform(post("/api/cart")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content("{\"manualBuildId\":" + buildId + ",\"quantity\":1}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].thumbnailUrl").value(housing87.getThumbnailUrl()))
                .andExpect(jsonPath("$.data[0].partDetails.length()").value(4))
                .andExpect(jsonPath("$.data[0].partDetails[0].partType").value("HOUSING"))
                .andExpect(jsonPath("$.data[0].partDetails[0].name").value("알루미늄 87 하우징"))
                .andExpect(jsonPath("$.data[0].partDetails[0].unitPrice").value(100000))
                .andExpect(jsonPath("$.data[0].partDetails[0].thumbnailUrl").value(housing87.getThumbnailUrl()))
                .andExpect(jsonPath("$.data[0].partDetails[3].partType").value("KEYCAP"))
                .andExpect(jsonPath("$.data[0].partDetails[3].thumbnailUrl").value(keycapPbt.getThumbnailUrl()));
    }

    @Test
    void resolveDeductAndRestoreCartItemsForOrderHandlesCustomBuildsAndMultipleKeycaps() throws Exception {
        Cookie[] cookies = signupAndLogin("cart-order-helper@example.com");
        User user = userRepository.findByEmail("cart-order-helper@example.com").orElseThrow();

        // 커스텀 빌드 1개 + 동일 상품의 서로 다른 디자인 커스텀 키캡 2개 + 빌드 공유 부품 단품 1개 추가
        String buildBody = """
                {
                  "buildName": "주문 연동용 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );
        String buildRes = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(buildBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int buildId = objectMapper.readTree(buildRes).path("data").path("buildId").asInt();

        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content("{\"manualBuildId\":" + buildId + ",\"quantity\":2}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content("{\"productId\":" + switchLinear5Pin.getProductId() + ",\"quantity\":3}"))
                .andExpect(status().isOk());

        String designA = "{\"keyType\":\"R1\",\"keySize\":\"1u\",\"customText\":\"A\"}";
        String designB = "{\"keyType\":\"R1\",\"keySize\":\"1u\",\"customText\":\"B\"}";
        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "productId", customKeycap.getProductId(),
                                "quantity", 1,
                                "customDesignData", designA
                        ))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "productId", customKeycap.getProductId(),
                                "quantity", 2,
                                "customDesignData", designB
                        ))))
                .andExpect(status().isOk());

        List<Integer> cartItemIds = cartItemRepository.findByUser_UserId(user.getUserId()).stream()
                .map(CartItem::getCartItemId)
                .toList();
        assertThat(cartItemIds).hasSize(4);

        List<CartOrderLine> lines = cartService.resolveCartItemsForOrder(user.getUserId(), cartItemIds);
        assertThat(lines).hasSize(4);

        CartOrderLine buildLine = lines.stream()
                .filter(l -> l.manualBuild() != null)
                .findFirst().orElseThrow();
        assertThat(buildLine.unitPrice()).isEqualTo(240_000); // 부품 4종(100+50+30+40=220k) + 공임 20k
        assertThat(buildLine.stockTargets()).hasSize(4);

        long keycapLineCount = lines.stream()
                .filter(l -> l.customDesignData() != null)
                .count();
        assertThat(keycapLineCount).isEqualTo(2);

        // 재고 차감: switchLinear5Pin 은 빌드(2) + 단품(3) = 총 5개 차감 (10 -> 5), 나머지는 빌드(2) 차감 (10 -> 8)
        cartService.deductStockForOrderLines(lines);
        assertThat(switchLinear5Pin.getStockQuantity()).isEqualTo(5);
        assertThat(housing87.getStockQuantity()).isEqualTo(8);
        assertThat(customKeycap.getStockQuantity()).isEqualTo(996);

        // 저장된 주문 구성을 기준으로 빌드 부품과 단품 재고를 복구합니다.
        Order order = new Order();
        order.setUser(user);
        order.setOrderNumber("ORD-STOCK-RESTORE");
        order.setOrdererName(user.getName());
        order.setOrdererEmail(user.getEmail());
        order.setOrdererPhone("01000000000");
        order.setPostalCode("00000");
        order.setRoadAddress("테스트 주소");
        order.setDetailAddress("테스트 상세");
        order.setOrderStatus(Order.OrderStatusType.ORDERED);
        order.setCreatedAt(LocalDateTime.now());
        entityManager.persist(order);
        for (CartOrderLine line : lines) {
            OrderItem oi = new OrderItem();
            oi.setOrder(order);
            oi.setProduct(line.product());
            oi.setManualBuild(line.manualBuild());
            oi.setAutoBuild(line.autoBuild());
            oi.setProductNameSnapshot(line.itemNameSnapshot());
            oi.setOrderedPrice(line.unitPrice());
            oi.setQuantity(line.quantity());
            entityManager.persist(oi);
        }
        cartService.restoreStockForOrder(order.getOrderId());
        assertThat(switchLinear5Pin.getStockQuantity()).isEqualTo(10);
        assertThat(housing87.getStockQuantity()).isEqualTo(10);
        assertThat(customKeycap.getStockQuantity()).isEqualTo(999);

        // 누적 수량이 가용 재고를 초과하면 예외 발생 확인 (현재 switchLinear5Pin 재고 10, 장바구니 누적 5 -> 재고를 4로 낮춰 테스트)
        switchLinear5Pin.setStockQuantity(4);
        assertThatThrownBy(() -> cartService.resolveCartItemsForOrder(user.getUserId(), cartItemIds))
                .isInstanceOf(InvalidStateException.class)
                .hasMessageContaining("재고가 부족합니다");
    }

    @Test
    void cartUpdateRejectsQuantityExceedingSharedPartStockAndExposesTotalStock() throws Exception {
        Cookie[] cookies = signupAndLogin("cart-shared-stock@example.com");

        String buildBody = """
                {
                  "buildName": "공유 재고 검증 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );

        String buildRes = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(buildBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int buildId = objectMapper.readTree(buildRes).path("data").path("buildId").asInt();

        // housing87 총 재고 10개 중 단품 6개 + 빌드 4개 담기 (= 합계 10개)
        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content("{\"productId\":" + housing87.getProductId() + ",\"quantity\":6}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/cart").cookie(cookies).contentType("application/json")
                        .content("{\"manualBuildId\":" + buildId + ",\"quantity\":4}"))
                .andExpect(status().isOk());

        String cartJson = mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andReturn().getResponse().getContentAsString();

        JsonNode items = objectMapper.readTree(cartJson).path("data");
        int standaloneId = -1;
        int buildCartId = -1;
        for (JsonNode row : items) {
            if (!row.path("manualBuildId").isNull()) {
                buildCartId = row.path("cartItemId").asInt();
                assertThat(row.path("stockQuantity").asInt()).isEqualTo(4);
                assertThat(row.path("totalStockQuantity").asInt()).isEqualTo(10);
                assertThat(row.path("partDetails").get(0).path("stockQuantity").asInt()).isEqualTo(10);
            } else {
                standaloneId = row.path("cartItemId").asInt();
                assertThat(row.path("stockQuantity").asInt()).isEqualTo(6);
                assertThat(row.path("totalStockQuantity").asInt()).isEqualTo(10);
            }
        }
        assertThat(standaloneId).isPositive();
        assertThat(buildCartId).isPositive();

        // 단품 6개 + 빌드 5개(=11개 > 10개) 요청 시 조용히 4로 덮어쓰지 않고 400 거부해야 함
        mvc.perform(patch("/api/cart/" + buildCartId)
                        .cookie(cookies)
                        .contentType("application/json")
                        .content("{\"quantity\":5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 빌드 수량 그대로 4개 유지 확인
        String afterJson = mvc.perform(get("/api/cart").cookie(cookies))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        for (JsonNode row : objectMapper.readTree(afterJson).path("data")) {
            if (row.path("cartItemId").asInt() == buildCartId) {
                assertThat(row.path("quantity").asInt()).isEqualTo(4);
            }
        }
    }

    @Test
    void myOrdersIncludeCustomBuildRepresentativeAndPartThumbnails() throws Exception {
        Cookie[] cookies = signupAndLogin("order-build-thumb@example.com");
        User user = userRepository.findByEmail("order-build-thumb@example.com").orElseThrow();

        String buildBody = """
                {
                  "buildName": "주문 썸네일 검증 빌드",
                  "housingProductId": %d,
                  "pcbProductId": %d,
                  "switchProductId": %d,
                  "keycapProductId": %d,
                  "includeAssembly": true
                }
                """.formatted(
                housing87.getProductId(),
                pcb87Wireless.getProductId(),
                switchLinear5Pin.getProductId(),
                keycapPbt.getProductId()
        );

        String buildRes = mvc.perform(post("/api/builds/manual")
                        .cookie(cookies)
                        .contentType("application/json")
                        .content(buildBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int buildId = objectMapper.readTree(buildRes).path("data").path("buildId").asInt();
        ManualBuild manualBuild = manualBuildRepository.findById(buildId).orElseThrow();

        Order order = new Order();
        order.setUser(user);
        order.setOrderNumber("ORD-BUILD-THUMB");
        order.setOrdererName(user.getName());
        order.setOrdererEmail(user.getEmail());
        order.setOrdererPhone("01012345678");
        order.setPostalCode("04524");
        order.setRoadAddress("서울 세종대로");
        order.setDetailAddress("101호");
        order.setOrderStatus(Order.OrderStatusType.ORDERED);
        order.setTotalProductAmount(240_000);
        order.setCouponDiscountAmount(0);
        order.setDeliveryFee(0);
        order.setFinalPayAmount(240_000);
        order.setOrderedAt(LocalDateTime.now());
        order.setCreatedAt(LocalDateTime.now());
        entityManager.persist(order);

        OrderItem orderItem = new OrderItem();
        orderItem.setOrder(order);
        orderItem.setManualBuild(manualBuild);
        orderItem.setProductNameSnapshot(manualBuild.getBuildName());
        orderItem.setOrderedPrice(240_000);
        orderItem.setQuantity(1);
        entityManager.persist(orderItem);
        entityManager.flush();

        mvc.perform(get("/api/orders/me").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].items[0].thumbnailUrl").value(housing87.getThumbnailUrl()))
                .andExpect(jsonPath("$.data[0].items[0].parts.length()").value(4))
                .andExpect(jsonPath("$.data[0].items[0].parts[0].partType").value("HOUSING"))
                .andExpect(jsonPath("$.data[0].items[0].parts[0].thumbnailUrl").value(housing87.getThumbnailUrl()))
                .andExpect(jsonPath("$.data[0].items[0].parts[3].partType").value("KEYCAP"))
                .andExpect(jsonPath("$.data[0].items[0].parts[3].thumbnailUrl").value(keycapPbt.getThumbnailUrl()));

        // 하우징 썸네일이 비어 있으면 다음 우선순위인 키캡 썸네일을 대표 이미지로 선택
        housing87.setThumbnailUrl("");
        productRepository.saveAndFlush(housing87);

        mvc.perform(get("/api/orders/me/{orderNumber}", order.getOrderNumber()).cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].thumbnailUrl").value(keycapPbt.getThumbnailUrl()));
    }
}
