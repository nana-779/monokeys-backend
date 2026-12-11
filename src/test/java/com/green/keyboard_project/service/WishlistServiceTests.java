package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.wishlist.WishlistItemResponse;
import com.green.keyboard_project.dto.wishlist.WishlistStatusResponse;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.entity.Wishlist;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.WishlistRepository;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.internal.SQLExceptionTypeDelegate;
import org.hibernate.exception.internal.SQLStateConversionDelegate;
import org.hibernate.exception.internal.StandardSQLExceptionConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WishlistServiceTests {
    private static final int USER_ID = 3;
    private static final int PRODUCT_ID = 7;
    private static final String UNIQUE_KEY = "wishlist.uq_wishlist_user_product";

    @Mock private WishlistRepository wishlists;
    @Mock private ProductRepository products;
    @Mock private AuthService auth;
    @Mock private WishlistRegistrationLocks registrationLocks;
    @Mock private PlatformTransactionManager transactionManager;
    private WishlistService service;
    private Product loadedProduct;

    @BeforeEach
    void setUp() {
        service = new WishlistService(wishlists, products, auth, registrationLocks, transactionManager);
        lenient().when(registrationLocks.withWaitLimits(any()))
                .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
        lenient().when(registrationLocks.lockParents(USER_ID, PRODUCT_ID))
                .thenAnswer(invocation -> new WishlistRegistrationLocks.ProductState(
                        loadedProduct.isActive(), loadedProduct.isDeleted(),
                        loadedProduct.getCategory() == null ? null : loadedProduct.getCategory().getCategoryId()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5})
    void registersActiveProductsIncludingSoldOutWithoutChangingStock(int stock) {
        stubTransactions();
        User user = new User();
        when(auth.getActiveUser(USER_ID)).thenReturn(user);
        Product product = stubProduct(true, false, stock);

        assertThat(service.add(USER_ID, PRODUCT_ID)).isEqualTo(new WishlistStatusResponse(PRODUCT_ID, true));

        ArgumentCaptor<Wishlist> saved = ArgumentCaptor.forClass(Wishlist.class);
        verify(wishlists).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUser()).isSameAs(user);
        assertThat(saved.getValue().getProduct()).isSameAs(product);
        assertThat(saved.getValue().getCreatedAt()).isNotNull();
        assertThat(product.getStockQuantity()).isEqualTo(stock);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void repeatedPutKeepsTheOriginalRowEvenAfterSalesStop(boolean active) {
        stubTransactions();
        stubProduct(active, false, 1);
        when(wishlists.existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID)).thenReturn(true);

        assertThat(service.add(USER_ID, PRODUCT_ID).wishlisted()).isTrue();
        verify(wishlists, never()).saveAndFlush(any());
        verify(registrationLocks, never()).lockParents(anyInt(), anyInt());
    }

    @Test
    void rejectsNewWishlistForInactiveProduct() {
        stubTransactions();
        stubProduct(false, false, 1);

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isInstanceOf(ResourceConflictException.class);
        verify(wishlists, never()).saveAndFlush(any());
    }

    @Test
    void rejectsCustomKeycapEditorProduct() {
        stubTransactions();
        Product product = stubProduct(true, false, 1);
        Category category = new Category();
        category.setCategoryId("keycap-custom");
        product.setCategory(category);

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isInstanceOf(ResourceConflictException.class);
        verifyNoInteractions(wishlists);
    }

    @Test
    void rejectsDeletedProductBeforeCheckingExistingWishlist() {
        stubTransactions();
        stubProduct(false, true, 0);

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(wishlists);
    }

    @Test
    void rejectsMissingProduct() {
        stubTransactions();
        when(products.findById(PRODUCT_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(wishlists);
    }

    @Test
    void confirmsDuplicateInNewReadOnlyTransactionAfterInsertRollback() {
        SimpleTransactionStatus insert = new SimpleTransactionStatus();
        SimpleTransactionStatus recheck = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any())).thenReturn(insert, recheck);
        stubProduct(true, false, 1);
        when(wishlists.existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID)).thenReturn(false, true);
        when(wishlists.saveAndFlush(any())).thenThrow(integrityFailure(1062, UNIQUE_KEY));

        assertThat(service.add(USER_ID, PRODUCT_ID).wishlisted()).isTrue();

        var order = inOrder(transactionManager, wishlists);
        order.verify(transactionManager).getTransaction(argThat(tx ->
                tx.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW && !tx.isReadOnly()));
        order.verify(wishlists).saveAndFlush(any());
        order.verify(transactionManager).rollback(insert);
        order.verify(transactionManager).getTransaction(argThat(tx ->
                tx.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW && tx.isReadOnly()));
        order.verify(wishlists).existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID);
        order.verify(transactionManager).commit(recheck);
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_wishlist_user_product", UNIQUE_KEY})
    void recognizesConstraintNameExtractedFromSimulatedMysqlDriverError(String key) {
        stubTransactions();
        stubProduct(true, false, 1);
        when(wishlists.existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID)).thenReturn(false, true);
        var mysql = new MySQLDialect();
        var converter = new StandardSQLExceptionConverter(mysql.buildSQLExceptionConversionDelegate(),
                new SQLExceptionTypeDelegate(mysql), new SQLStateConversionDelegate(mysql));
        var driverError = new SQLIntegrityConstraintViolationException(
                "Duplicate entry '3-7' for key '" + key + "'", "23000", 1062);
        var translated = new HibernateJpaDialect().translateExceptionIfPossible(
                converter.convert(driverError, "저장 실패", null));
        assertThat(translated).isInstanceOf(DataIntegrityViolationException.class);
        when(wishlists.saveAndFlush(any())).thenThrow(translated);

        assertThat(service.add(USER_ID, PRODUCT_ID).wishlisted()).isTrue();
        verify(wishlists, times(2)).existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID);
    }

    @Test
    void propagatesDuplicateWhenMemberRowCannotBeConfirmed() {
        stubTransactions();
        stubProduct(true, false, 1);
        var failure = integrityFailure(1062, UNIQUE_KEY);
        when(wishlists.saveAndFlush(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isSameAs(failure);
        verify(wishlists, times(2)).existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID);
    }

    @Test
    void propagatesDifferentUniqueConstraintWithoutRetry() {
        assertUnrelatedFailureIsPropagated(integrityFailure(1062, "wishlist.PRIMARY"));
    }

    @Test
    void propagatesForeignKeyViolationWithoutRetry() {
        assertUnrelatedFailureIsPropagated(integrityFailure(1452, "fk_wishlist_product"));
    }

    @Test
    void scopesListAndBatchToActiveMemberAndReturnsCurrentStatuses() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 1, 9, 30);
        var items = List.of(
                new WishlistItemResponse(7, "상품 A", 1000, "/a.png", true, 2, createdAt),
                new WishlistItemResponse(8, "상품 B", 2000, null, true, 0, createdAt),
                new WishlistItemResponse(9, "상품 C", 3000, null, false, 2, createdAt));
        var page = PageRequest.of(0, 20);
        var ids = List.of(7, 9, 11);
        when(wishlists.findVisibleItems(USER_ID, page)).thenReturn(new PageImpl<>(items, page, 3));
        when(wishlists.findVisibleProductIds(USER_ID, ids)).thenReturn(List.of(7, 9));

        var result = service.getItems(USER_ID, 0, 20);

        assertThat(result.content()).containsExactlyElementsOf(items);
        assertThat(result.content()).extracting(WishlistItemResponse::status).containsExactly(
                WishlistItemResponse.Status.ACTIVE, WishlistItemResponse.Status.SOLD_OUT,
                WishlistItemResponse.Status.INACTIVE);
        assertThat(result.pageNumber()).isZero();
        assertThat(result.pageSize()).isEqualTo(20);
        assertThat(result.totalElements()).isEqualTo(3);
        assertThat(result.totalPages()).isEqualTo(1);
        assertThat(service.getStatuses(USER_ID, ids).productIds()).containsExactly(7, 9);
        verify(auth, times(2)).getActiveUser(USER_ID);
    }

    @Test
    void repeatedDeleteRemovesOnlyTheMembersRowWithoutLookingUpProduct() {
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThat(service.remove(USER_ID, PRODUCT_ID)).isEqualTo(new WishlistStatusResponse(PRODUCT_ID, false));
        }
        verify(auth, times(2)).getActiveUser(USER_ID);
        verify(wishlists, times(2)).deleteByUserAndProduct(USER_ID, PRODUCT_ID);
        verifyNoInteractions(products);
    }

    @Test
    void inactiveMembersCannotReadOrWriteWishlist() {
        stubTransactions();
        when(auth.getActiveUser(USER_ID)).thenThrow(new UnauthenticatedException("로그인이 필요합니다."));

        assertThatThrownBy(() -> service.getItems(USER_ID, 0, 20)).isInstanceOf(UnauthenticatedException.class);
        assertThatThrownBy(() -> service.getStatuses(USER_ID, List.of(PRODUCT_ID)))
                .isInstanceOf(UnauthenticatedException.class);
        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isInstanceOf(UnauthenticatedException.class);
        assertThatThrownBy(() -> service.remove(USER_ID, PRODUCT_ID)).isInstanceOf(UnauthenticatedException.class);
        verifyNoInteractions(wishlists, products);
    }

    private Product stubProduct(boolean active, boolean deleted, int stock) {
        Product product = new Product();
        product.setProductId(PRODUCT_ID);
        product.setActive(active);
        product.setDeleted(deleted);
        product.setStockQuantity(stock);
        loadedProduct = product;
        when(products.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        return product;
    }

    private void stubTransactions() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
    }

    private void assertUnrelatedFailureIsPropagated(DataIntegrityViolationException failure) {
        stubTransactions();
        stubProduct(true, false, 1);
        when(wishlists.saveAndFlush(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.add(USER_ID, PRODUCT_ID)).isSameAs(failure);
        verify(wishlists).existsByUser_UserIdAndProduct_ProductId(USER_ID, PRODUCT_ID);
        verify(transactionManager).getTransaction(any());
    }

    private static DataIntegrityViolationException integrityFailure(int errorCode, String constraint) {
        return new DataIntegrityViolationException("저장 실패", new ConstraintViolationException(
                "무결성 제약 위반", new SQLException("저장 실패", "23000", errorCode), constraint));
    }
}
