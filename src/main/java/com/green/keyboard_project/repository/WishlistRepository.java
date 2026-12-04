package com.green.keyboard_project.repository;

import com.green.keyboard_project.dto.wishlist.WishlistItemResponse;
import com.green.keyboard_project.entity.Wishlist;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface WishlistRepository extends JpaRepository<Wishlist, Integer> {
    // 상품을 한 번에 조인해 현재 가격과 상태를 읽고, 등록 시각이 같은 행도 순서를 고정한다.
    @Query(value = """
            select new com.green.keyboard_project.dto.wishlist.WishlistItemResponse(
                p.productId, p.name, p.basePrice, p.thumbnailUrl,
                p.isActive, p.stockQuantity, w.createdAt)
            from Wishlist w join w.product p
            where w.user.userId = :userId and p.isDeleted = false
            order by w.createdAt desc, w.wishlistId desc
            """, countQuery = """
            select count(w) from Wishlist w join w.product p
            where w.user.userId = :userId and p.isDeleted = false
            """)
    Page<WishlistItemResponse> findVisibleItems(@Param("userId") int userId, Pageable pageable);

    boolean existsByUser_UserIdAndProduct_ProductId(int userId, int productId);

    @Query("""
            select p.productId from Wishlist w join w.product p
            where w.user.userId = :userId and p.isDeleted = false and p.productId in :productIds
            order by p.productId
            """)
    List<Integer> findVisibleProductIds(@Param("userId") int userId,
                                        @Param("productIds") List<Integer> productIds);

    // 본인과 상품 ID로만 삭제한다. 대상 행이 없어도 성공으로 처리할 수 있다.
    @Modifying
    @Query("delete from Wishlist w where w.user.userId = :userId and w.product.productId = :productId")
    void deleteByUserAndProduct(@Param("userId") int userId, @Param("productId") int productId);
}
