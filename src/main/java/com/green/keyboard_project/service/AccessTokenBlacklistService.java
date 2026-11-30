package com.green.keyboard_project.service;

import com.green.keyboard_project.entity.AccessTokenBlacklist;
import com.green.keyboard_project.repository.AccessTokenBlacklistRepository;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.security.TokenHasher;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.TimeUnit;

// Access Token 블랙리스트: 로그아웃·탈퇴·비밀번호 변경으로 무효가 된 토큰을 만료 전까지 막기 위한 목록
@Slf4j
@Service
@RequiredArgsConstructor
public class AccessTokenBlacklistService {

    private final AccessTokenBlacklistRepository blacklistRepository;
    private final JwtTokenProvider jwtTokenProvider;

    // 지금 쓰던 Access Token을 블랙리스트에 등록
    // 서명이 맞고 아직 만료되지 않은 Access Token만 등록 (가짜 토큰으로 테이블을 부풀리지 못하게)
    @Transactional
    public void add(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) return;

        Claims claims;
        try {
            claims = jwtTokenProvider.parse(accessToken);
        } catch (JwtException | IllegalArgumentException e) {
            return; // 위조·만료 토큰은 이미 쓸 수 없으므로 등록할 필요 없음
        }
        if (!JwtTokenProvider.TYPE_ACCESS.equals(claims.get("type", String.class))) return;

        String hash = TokenHasher.sha256(accessToken);
        if (blacklistRepository.existsByToken(hash)) return; // 이미 등록된 토큰은 다시 넣지 않음

        AccessTokenBlacklist entry = new AccessTokenBlacklist();
        entry.setToken(hash);
        // 만료 시각은 토큰 안의 exp 값을 그대로 사용 (이 시각이 지나면 행을 지워도 됨)
        entry.setExpirationDatetime(LocalDateTime.ofInstant(claims.getExpiration().toInstant(), ZoneId.systemDefault()));
        blacklistRepository.save(entry);
    }

    // 요청마다 확인: 이 Access Token이 블랙리스트에 있는지 (해시로 비교)
    @Transactional(readOnly = true)
    public boolean isBlacklisted(String accessToken) {
        return blacklistRepository.existsByToken(TokenHasher.sha256(accessToken));
    }

    // 10분마다 만료 시각이 지난 행 삭제
    // 만료된 토큰은 블랙리스트가 없어도 서명 검사에서 거절되므로 지워도 안전함 → 테이블을 작게 유지해 조회를 빠르게
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    @Transactional
    public void deleteExpired() {
        int deleted = blacklistRepository.deleteExpired(LocalDateTime.now());
        if (deleted > 0) {
            log.info("만료된 Access Token 블랙리스트 {}건 삭제", deleted);
        }
    }
}
