package com.green.keyboard_project.repository;

import com.green.keyboard_project.entity.AccessTokenBlacklist;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public interface AccessTokenBlacklistRepository extends JpaRepository<AccessTokenBlacklist, Integer> {

    // 요청마다 확인: 이 토큰(해시)이 블랙리스트에 있는지
    boolean existsByToken(String token);

    // 주기적 정리: 만료 시각이 지난 행 한 번에 삭제, 지운 개수 반환
    @Modifying
    @Query("DELETE FROM AccessTokenBlacklist b WHERE b.expirationDatetime < :now")
    int deleteExpired(@Param("now") LocalDateTime now);
}
