package com.green.keyboard_project.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

// 로그아웃·탈퇴 등으로 무효가 된 Access Token 목록
// 토큰 원문 대신 SHA-256 해시를 저장 (DB가 노출돼도 진짜 토큰은 알 수 없게)
// 테이블은 공용 DB에 이미 있음 → 컬럼 이름·타입·길이를 테이블과 똑같이 맞춤 (인덱스는 엔티티에 적지 않음)
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "access_token_blacklist")
public class AccessTokenBlacklist {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private int id;

    // Access Token의 SHA-256 해시 (64자)
    @Column(name = "token", nullable = false, length = 1024)
    private String token;

    // 원래 토큰의 만료 시각. 이 시각이 지나면 토큰 자체가 무효라서 행을 지워도 됨
    @Column(name = "expiration_datetime", nullable = false)
    private LocalDateTime expirationDatetime;
}
