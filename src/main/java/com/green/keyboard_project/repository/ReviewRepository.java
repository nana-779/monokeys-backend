package com.green.keyboard_project.repository;

import com.green.keyboard_project.entity.OrderItem;
import com.green.keyboard_project.entity.Review;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ReviewRepository extends JpaRepository<Review, Integer> {

    Optional<Review> findByOrderItem_OrderItemId(int orderItemId);

    List<Review> findByOrderItem_OrderItemIdIn(Collection<Integer> orderItemIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Review r where r.reviewId = :reviewId")
    Optional<Review> findByIdForUpdate(@Param("reviewId") int reviewId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select oi from OrderItem oi where oi.orderItemId = :orderItemId")
    Optional<OrderItem> findOrderItemByIdForUpdate(@Param("orderItemId") int orderItemId);

    @Query(
            value = """
                    select r from Review r
                    join fetch r.user u
                    join fetch r.product p
                    join fetch r.orderItem oi
                    join fetch oi.order o
                    where r.product.productId = :productId and r.deletedAt is null
                    """,
            countQuery = """
                    select count(r) from Review r
                    where r.product.productId = :productId and r.deletedAt is null
                    """
    )
    Page<Review> findActiveByProductId(@Param("productId") int productId, Pageable pageable);

    @Query(
            value = """
                    select r from Review r
                    join fetch r.user u
                    join fetch r.product p
                    join fetch r.orderItem oi
                    join fetch oi.order o
                    where r.product.productId = :productId
                      and r.deletedAt is null
                      and exists (select 1 from ReviewImage ri where ri.review = r)
                    """,
            countQuery = """
                    select count(r) from Review r
                    where r.product.productId = :productId
                      and r.deletedAt is null
                      and exists (select 1 from ReviewImage ri where ri.review = r)
                    """
    )
    Page<Review> findActivePhotoReviewsByProductId(@Param("productId") int productId, Pageable pageable);

    @Query("""
            select r.rating, count(r) from Review r
            where r.product.productId = :productId and r.deletedAt is null
            group by r.rating
            """)
    List<Object[]> findRatingDistributionByProductId(@Param("productId") int productId);

    @Query("""
            select count(r) from Review r
            where r.product.productId = :productId
              and r.deletedAt is null
              and exists (select 1 from ReviewImage ri where ri.review = r)
            """)
    long countPhotoReviewsByProductId(@Param("productId") int productId);

    @Query(
            value = """
                    select r from Review r
                    join fetch r.product p
                    join fetch r.orderItem oi
                    join fetch oi.order o
                    where r.user.userId = :userId and r.deletedAt is null
                    """,
            countQuery = """
                    select count(r) from Review r
                    where r.user.userId = :userId and r.deletedAt is null
                    """
    )
    Page<Review> findActiveByUserId(@Param("userId") int userId, Pageable pageable);

    @Query("""
            select oi from OrderItem oi
            join fetch oi.order o
            join fetch oi.product p
            where o.user.userId = :userId
              and o.user.isDeleted = false
              and o.orderStatus = com.green.keyboard_project.entity.Order$OrderStatusType.CONFIRMED
              and oi.product is not null
              and oi.manualBuild is null
              and oi.autoBuild is null
              and exists (
                  select 1 from OrderDelivery d
                  where d.order = o
                    and d.deliveryStatus = com.green.keyboard_project.entity.OrderDelivery$DeliveryStatusType.DELIVERED
                    and d.receiptConfirmedAt is not null
              )
              and exists (
                  select 1 from Payment pay
                  where pay.order = o
                    and pay.paymentStatus = com.green.keyboard_project.entity.Payment$PaymentStatusType.PAID
                    and pay.cancelledAt is null
                    and not exists (
                        select 1 from Refund rf
                        where rf.payment = pay
                          and rf.status in (
                              com.green.keyboard_project.entity.Refund$RefundStatusType.REQUESTED,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.PENDING_APPROVAL,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.AWAITING_RETURN,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.APPROVED,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.COMPLETED
                          )
                          and rf.lines is empty
                    )
                    and coalesce((
                        select sum(l.quantity) from Refund rf
                        join rf.lines l
                        where rf.payment = pay
                          and rf.status in (
                              com.green.keyboard_project.entity.Refund$RefundStatusType.REQUESTED,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.PENDING_APPROVAL,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.AWAITING_RETURN,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.APPROVED,
                              com.green.keyboard_project.entity.Refund$RefundStatusType.COMPLETED
                          )
                          and key(l) = oi.orderItemId
                    ), 0) < oi.quantity
              )
              and not exists (
                  select 1 from Review r where r.orderItem = oi
              )
            order by coalesce(o.orderedAt, o.createdAt) desc, oi.orderItemId desc
            """)
    List<OrderItem> findWritableOrderItemsByUserId(@Param("userId") int userId);

    @Query("""
            select o.orderId, o.orderNumber, d.deliveryStatus, d.receiptConfirmedAt,
                   pay.paymentId, pay.paymentStatus, pay.cancelledAt
            from Order o
            left join OrderDelivery d on d.order = o
            left join Payment pay on pay.order = o
            where o.user.userId = :userId
              and o.user.isDeleted = false
              and o.orderStatus = com.green.keyboard_project.entity.Order$OrderStatusType.CONFIRMED
            order by coalesce(o.orderedAt, o.createdAt) desc, o.orderId desc
            """)
    List<Object[]> findConfirmedOrderMetaByUserId(@Param("userId") int userId);

    @Query("""
            select distinct rf.payment.paymentId from Refund rf
            where rf.payment.paymentId in :paymentIds
              and rf.status in (
                  com.green.keyboard_project.entity.Refund$RefundStatusType.REQUESTED,
                  com.green.keyboard_project.entity.Refund$RefundStatusType.PENDING_APPROVAL,
                  com.green.keyboard_project.entity.Refund$RefundStatusType.AWAITING_RETURN,
                  com.green.keyboard_project.entity.Refund$RefundStatusType.APPROVED,
                  com.green.keyboard_project.entity.Refund$RefundStatusType.COMPLETED
              )
            """)
    List<Integer> findPaymentIdsWithBlockingRefund(@Param("paymentIds") Collection<Integer> paymentIds);

    @Query("""
            select key(l), sum(l.quantity)
            from Refund rf
            join rf.lines l
            where key(l) in :orderItemIds
              and rf.status in (
                    com.green.keyboard_project.entity.Refund$RefundStatusType.REQUESTED,
                    com.green.keyboard_project.entity.Refund$RefundStatusType.PENDING_APPROVAL,
                    com.green.keyboard_project.entity.Refund$RefundStatusType.AWAITING_RETURN,
                    com.green.keyboard_project.entity.Refund$RefundStatusType.APPROVED,
                    com.green.keyboard_project.entity.Refund$RefundStatusType.COMPLETED
              )
            group by key(l)
            """)
    List<Object[]> findRefundedQuantitiesByOrderItemIds(@Param("orderItemIds") Collection<Integer> orderItemIds);
}
