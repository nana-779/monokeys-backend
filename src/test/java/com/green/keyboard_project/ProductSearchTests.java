package com.green.keyboard_project;

import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductSpec;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.entity.Wishlist;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ProductSpecRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.WishlistRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class ProductSearchTests {

    @Autowired WebApplicationContext context;
    @Autowired CategoryRepository categoryRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductSpecRepository productSpecRepository;
    @Autowired UserRepository userRepository;
    @Autowired WishlistRepository wishlistRepository;

    private MockMvc mvc;
    private Category switchesCat;
    private Product linearProduct;
    private Product pbtProduct;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();

        switchesCat = categoryRepository.save(new Category("switches", null, "스위치", 3));
        Category linear = categoryRepository.save(new Category("switch-linear", switchesCat, "리니어", 1));
        Category keycaps = categoryRepository.save(new Category("keycaps", null, "키캡", 4));
        Category pbt = categoryRepository.save(new Category("keycap-pbt", keycaps, "PBT", 1));

        linearProduct = createProduct(linear, "Gateron Oil King 리니어", "깊은 로우피치 타건감 스위치", 6500, 30, true, false);
        saveSpec(linearProduct, null, null, null, "LINEAR");

        pbtProduct = createProduct(pbt, "MONO PBT Minimal Set", "클래식 65% 호환 염료승화 키캡", 49000, 15, true, false);
        saveSpec(pbtProduct, "65%", null, "PBT", null);

        // 품절/삭제 상품은 검색 결과에서 제외되어야 함
        createProduct(linear, "Gateron Oil King 품절판", "재고 0 제외 테스트", 5500, 0, true, false);
        createProduct(linear, "Gateron Oil King 삭제판", "삭제 상품 제외 테스트", 5500, 10, true, true);
    }

    @Test
    void searchesAcrossNameDescriptionCategoryAndSpecsExcludingInactive() throws Exception {
        mvc.perform(get("/api/products").param("keyword", "oil king"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content", hasSize(1)))
                .andExpect(jsonPath("$.data.content[0].name").value("Gateron Oil King 리니어"));

        mvc.perform(get("/api/products").param("keyword", "65%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("MONO PBT Minimal Set"));

        mvc.perform(get("/api/products").param("keyword", "스위치"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1));

        // 다중 단어 AND 검색: 필드/단어 순서와 무관하게 모든 키워드 토큰 포함 시 매칭
        mvc.perform(get("/api/products").param("keyword", "스위치 oil"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("Gateron Oil King 리니어"));

        mvc.perform(get("/api/products").param("keyword", "PBT 65%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("MONO PBT Minimal Set"));

        // size 상한(100) 방어 검증
        mvc.perform(get("/api/products").param("size", "9999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(100));
    }

    @Test
    void supportsPriceSortingAndWildcardEscaping() throws Exception {
        mvc.perform(get("/api/products").param("sort", "price_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].basePrice").value(49000))
                .andExpect(jsonPath("$.data.content[1].basePrice").value(6500));

        // 단독 '_' 입력 시 모든 상품을 긁어오지 않고 리터럴 '_' 매칭만 수행
        mvc.perform(get("/api/products").param("keyword", "___"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void returnsDynamicSearchSuggestionsFromActiveInventoryAndWishlist() throws Exception {
        // 재고 0인 소분류('택타일')와 찜 많은 활성 소분류('리니어' vs '저소음') 생성
        Category silent = categoryRepository.save(new Category("switch-silent", switchesCat, "저소음", 2));
        Category soldOutCat = categoryRepository.save(new Category("switch-tactile", switchesCat, "택타일", 3));
        Product silentProd = createProduct(silent, "Boba Silent Pink", "조용한 저소음", 7000, 20, true, false);
        createProduct(soldOutCat, "Holy Panda Tactile", "품절 테스트", 8000, 0, true, false);

        LocalDateTime now = LocalDateTime.now();
        User u = new User();
        u.setEmail("wish-test@example.com");
        u.setPassword("encodedPw");
        u.setName("테스터");
        u.setRole(User.RoleType.USER);
        u.setDeleted(false);
        u.setCreatedAt(now);
        u.setUpdatedAt(now);
        userRepository.save(u);

        Wishlist w = new Wishlist();
        w.setUser(u);
        w.setProduct(silentProd);
        w.setCreatedAt(now);
        wishlistRepository.save(w);

        mvc.perform(get("/api/products/search-suggestions").param("limit", "6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[0]").value("저소음"));
    }

    @Test
    void filtersPcbProductsByLayoutSubcategoriesAlongsideTypeSubcategories() throws Exception {
        Category housingCat = categoryRepository.save(new Category("housing", null, "하우징", 1));
        Category housingAlu = categoryRepository.save(new Category("housing-alu", housingCat, "알루미늄", 1));
        Category pcbCat = categoryRepository.save(new Category("pcb", null, "기판 (PCB)", 2));
        Category kb65 = categoryRepository.save(new Category("kb-65", pcbCat, "65%", 1));
        Category kb75 = categoryRepository.save(new Category("kb-75", pcbCat, "75%", 2));
        Category kbTkl = categoryRepository.save(new Category("kb-tkl", pcbCat, "텐키리스", 3));
        Category hotswap = categoryRepository.save(new Category("pcb-hotswap", pcbCat, "핫스왑", 4));
        Category solder = categoryRepository.save(new Category("pcb-solder", pcbCat, "솔더링", 5));
        Category wireless = categoryRepository.save(new Category("pcb-wireless", pcbCat, "유무선/블루투스", 6));

        // 동일 layout(65)을 가진 하우징은 PCB 65% 필터에 섞이면 안 됨
        Product alu65 = createProduct(housingAlu, "Alu 65 하우징", "하우징", 190000, 5, true, false);
        saveSpec(alu65, "65", "알루미늄", null, null);

        Product pcb65Hotswap = createProduct(hotswap, "65% 핫스왑 기판", "65배열", 55000, 10, true, false);
        saveSpec(pcb65Hotswap, "65", null, null, null);

        Product pcb65Wireless = createProduct(wireless, "65% 무선 기판", "65배열 무선", 69000, 10, true, false);
        saveSpec(pcb65Wireless, "65", null, null, null);

        Product pcb75Solder = createProduct(solder, "75% 솔더링 기판", "75배열", 45000, 10, true, false);
        saveSpec(pcb75Solder, "75", null, null, null);

        Product pcb87Hotswap = createProduct(hotswap, "87키 핫스왑 기판", "TKL", 59000, 10, true, false);
        saveSpec(pcb87Hotswap, "87", null, null, null);

        Product pcb87TklSlash = createProduct(wireless, "87/TKL 무선 기판", "TKL 듀얼", 65000, 10, true, false);
        saveSpec(pcb87TklSlash, "87/TKL", null, null, null);

        mvc.perform(get("/api/products").param("category", "pcb").param("subcategory", kb65.getCategoryId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        mvc.perform(get("/api/products").param("category", "pcb").param("subcategory", kb75.getCategoryId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].name").value("75% 솔더링 기판"));

        mvc.perform(get("/api/products").param("category", "pcb").param("subcategory", kbTkl.getCategoryId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        // 대분류 없이 kb-65 직접 조회 시에도 하우징(alu65)은 제외되고 PCB 2건만 조회되어야 함
        mvc.perform(get("/api/products").param("subcategory", kb65.getCategoryId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        // 기존 방식(핫스왑) 필터도 정상 동작해야 함
        mvc.perform(get("/api/products").param("category", "pcb").param("subcategory", hotswap.getCategoryId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));
    }

    private Product createProduct(
            Category category,
            String name,
            String description,
            int price,
            int stock,
            boolean active,
            boolean deleted
    ) {
        LocalDateTime now = LocalDateTime.now();
        Product p = new Product();
        p.setCategory(category);
        p.setName(name);
        p.setDescription(description);
        p.setBasePrice(price);
        p.setStockQuantity(stock);
        p.setThumbnailUrl("https://example.com/item.jpg");
        p.setActive(active);
        p.setDeleted(deleted);
        p.setCreatedAt(now);
        p.setUpdatedAt(now);
        return productRepository.save(p);
    }

    private void saveSpec(Product product, String layout, String housingMat, String keycapMat, String switchType) {
        ProductSpec spec = new ProductSpec();
        spec.setProduct(product);
        spec.setLayout(layout);
        spec.setHousingMaterial(housingMat);
        spec.setKeycapMaterial(keycapMat);
        spec.setSwitchType(switchType);
        productSpecRepository.save(spec);
    }
}
