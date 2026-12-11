package com.green.keyboard_project.repository;

import com.green.keyboard_project.entity.RefreshToken;
import com.green.keyboard_project.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Integer> {
    Optional<RefreshToken> findByTokenHash(String tokenHash); // 재발급 시 토큰 확인

    void deleteByUser(User user);             // 로그인 시 기존 토큰 삭제 (회원당 1개)

    void deleteByTokenHash(String tokenHash); // 로그아웃 시 해당 토큰 삭제

    // 재발급 시 토큰 교체: 옛 해시와 일치할 때만 새 해시로 바꿈 (확인과 교체를 한 번에)
    // 반환값 = 바뀐 행 수 (1이면 성공, 0이면 이미 다른 요청이 바꿈)
    @Modifying(clearAutomatically = true)
    @Query("UPDATE RefreshToken r SET r.tokenHash = :newHash, r.expiresAt = :newExpiresAt " +
           "WHERE r.tokenHash = :oldHash")
    int rotate(@Param("oldHash") String oldHash,
               @Param("newHash") String newHash,
               @Param("newExpiresAt") LocalDateTime newExpiresAt);
}
