package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.wishlist.WishlistItemResponse;
import com.green.keyboard_project.dto.wishlist.WishlistPageResponse;
import com.green.keyboard_project.dto.wishlist.WishlistProductsResponse;
import com.green.keyboard_project.dto.wishlist.WishlistStatusResponse;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.entity.Wishlist;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.WishlistRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

// 활성 회원 검증과 상품별 찜 정책을 트랜잭션 안에서 적용한다.
@Service
public class WishlistService {
    private static final String USER_PRODUCT_UNIQUE = "uq_wishlist_user_product";
    private static final int MYSQL_DUPLICATE_ENTRY = 1062;

    private final WishlistRepository wishlists;
    private final ProductRepository products;
    private final AuthService auth;
    private final WishlistRegistrationLocks registrationLocks;
    private final TransactionTemplate insertTransaction;
    private final TransactionTemplate duplicateCheckTransaction;

    public WishlistService(WishlistRepository wishlists, ProductRepository products,
                           AuthService auth, WishlistRegistrationLocks registrationLocks,
                           PlatformTransactionManager transactionManager) {
        this.wishlists = wishlists;
        this.products = products;
        this.auth = auth;
        this.registrationLocks = registrationLocks;
        this.insertTransaction = new TransactionTemplate(transactionManager);
        this.insertTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.duplicateCheckTransaction = new TransactionTemplate(transactionManager);
        this.duplicateCheckTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.duplicateCheckTransaction.setReadOnly(true);
    }

    @Transactional(readOnly = true)
    public WishlistPageResponse getItems(int userId, int page, int size) {
        auth.getActiveUser(userId);
        Page<WishlistItemResponse> result = wishlists.findVisibleItems(userId, PageRequest.of(page, size));
        return new WishlistPageResponse(result.getContent(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public WishlistProductsResponse getStatuses(int userId, List<Integer> productIds) {
        auth.getActiveUser(userId);
        return new WishlistProductsResponse(wishlists.findVisibleProductIds(userId, productIds));
    }

    // 복합 UNIQUE 제약이 동시에 들어온 삽입을 막는다. 다른 무결성 오류는 그대로 전파한다.
    public WishlistStatusResponse add(int userId, int productId) {
        try {
            insertTransaction.execute(tx -> registrationLocks.withWaitLimits(() -> {
                insertIfAbsent(userId, productId);
                return null;
            }));
        } catch (RuntimeException failure) {
            if (isLockConflict(failure)) {
                throw new ResourceConflictException("다른 요청을 처리 중입니다. 잠시 후 찜을 다시 시도해 주세요.");
            }
            // 삽입 트랜잭션이 롤백된 뒤 새 트랜잭션으로 같은 회원의 찜을 확인한다.
            if (!(failure instanceof DataIntegrityViolationException conflict)
                    || !isDuplicateWishlist(conflict)
                    || !confirmDuplicate(userId, productId)) {
                throw failure;
            }
        }
        return new WishlistStatusResponse(productId, true);
    }

    private boolean confirmDuplicate(int userId, int productId) {
        try {
            return Boolean.TRUE.equals(duplicateCheckTransaction.execute(tx ->
                    registrationLocks.withWaitLimits(() -> isAlreadyWishlisted(userId, productId))));
        } catch (RuntimeException failure) {
            if (isLockConflict(failure)) {
                throw new ResourceConflictException("다른 요청을 처리 중입니다. 잠시 후 찜을 다시 시도해 주세요.");
            }
            throw failure;
        }
    }

    // 해제 시 상품 조회나 재고 변경 없이 본인의 찜 행만 삭제한다.
    @Transactional
    public WishlistStatusResponse remove(int userId, int productId) {
        auth.getActiveUser(userId);
        wishlists.deleteByUserAndProduct(userId, productId);
        return new WishlistStatusResponse(productId, false);
    }

    private void insertIfAbsent(int userId, int productId) {
        User user = auth.getActiveUser(userId);
        Product product = findEligibleProduct(productId);
        // 이미 찜한 상품은 판매가 중지돼도 같은 행과 최초 등록 시각을 보존한다.
        if (wishlists.existsByUser_UserIdAndProduct_ProductId(userId, productId)) {
            return;
        }
        var state = registrationLocks.lockParents(userId, productId);
        validateEligibleProduct(state.deleted(), state.categoryId());
        if (!state.active()) {
            throw new ResourceConflictException("판매 중지 상품은 새로 찜할 수 없습니다.");
        }
        // 활성 상품은 품절이어도 등록할 수 있으며 찜 자체로 재고를 차감하지 않는다.
        Wishlist item = new Wishlist();
        item.setUser(user);
        item.setProduct(product);
        item.setCreatedAt(LocalDateTime.now());
        wishlists.saveAndFlush(item);
    }

    private boolean isAlreadyWishlisted(int userId, int productId) {
        auth.getActiveUser(userId);
        findEligibleProduct(productId);
        return wishlists.existsByUser_UserIdAndProduct_ProductId(userId, productId);
    }

    private Product findEligibleProduct(int productId) {
        Product product = products.findById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다."));
        validateEligibleProduct(product.isDeleted(),
                product.getCategory() == null ? null : product.getCategory().getCategoryId());
        return product;
    }

    private static void validateEligibleProduct(boolean deleted, String categoryId) {
        if (deleted) throw new ResourceNotFoundException("상품을 찾을 수 없습니다.");
        if ("keycap-custom".equalsIgnoreCase(categoryId)) {
            throw new ResourceConflictException("커스텀 키캡 편집용 상품은 찜할 수 없습니다.");
        }
    }

    private static boolean isLockConflict(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql
                    && (sql.getErrorCode() == 3572 || sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDuplicateWishlist(DataIntegrityViolationException failure) {
        for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && violation.getErrorCode() == MYSQL_DUPLICATE_ENTRY
                    && violation.getConstraintName() != null) {
                // MySQL은 제약 이름에 테이블명을 붙여 반환할 수 있다.
                String name = violation.getConstraintName().replace("\"", "").replace("'", "").replace("`", "");
                return USER_PRODUCT_UNIQUE.equalsIgnoreCase(name.substring(name.lastIndexOf('.') + 1));
            }
        }
        return false;
    }
}
