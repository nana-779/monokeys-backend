package com.green.keyboard_project.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

// 회원과 소셜 계정(카카오 등)의 연결 정보
// 카카오 계정 하나는 회원 한 명에게만, 회원 한 명당 카카오 계정은 하나만 연결됨 (DB 유니크 제약과 동일)
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "social_account", uniqueConstraints = {
        @UniqueConstraint(name = "uq_social_provider_user", columnNames = {"provider", "provider_user_id"}),
        @UniqueConstraint(name = "uq_social_user_provider", columnNames = {"user_id", "provider"})
})
public class SocialAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "social_account_id", nullable = false)
    private int socialAccountId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "provider", nullable = false)
    @Enumerated(EnumType.STRING)
    private Provider provider;

    // 소셜 플랫폼의 회원번호 (카카오 회원번호는 숫자지만 문자열로 저장)
    @Column(name = "provider_user_id", nullable = false, length = 100)
    private String providerUserId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    // DB의 provider 컬럼이 enum('KAKAO','NAVER','GOOGLE')이라 같은 값으로 맞춤
    // (지금은 KAKAO만 쓰지만, DB에 다른 값이 있으면 Java에 없는 값이라 읽을 때 오류가 나기 때문)
    public enum Provider {
        KAKAO, NAVER, GOOGLE
    }
}
