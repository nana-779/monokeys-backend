package com.green.keyboard_project.security;

import com.green.keyboard_project.service.AccessTokenBlacklistService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

// 모든 요청에서 쿠키의 Access Token을 꺼내 검증하고, 통과하면 "회원 N번의 요청"으로 표시
// 로그아웃·탈퇴·비밀번호 변경으로 블랙리스트에 오른 토큰은 서명이 맞아도 인증하지 않음
@Slf4j
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;
    private final AccessTokenBlacklistService blacklistService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = findCookie(request, AuthCookieFactory.ACCESS_COOKIE);
        if (token != null && !token.isBlank()) {
            try {
                Claims claims = jwtTokenProvider.parse(token);
                if (JwtTokenProvider.TYPE_ACCESS.equals(claims.get("type", String.class))
                        && !isBlacklisted(token)) {
                    Integer userId = Integer.valueOf(claims.getSubject());
                    String role = claims.get("role", String.class);
                    var auth = new UsernamePasswordAuthenticationToken(
                            userId, null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            } catch (JwtException | IllegalArgumentException e) {
                // 만료·위조 토큰: 인증 없이 진행 → 보호된 API는 401
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }

    // 서명이 맞는 토큰만 여기까지 오므로, 가짜 토큰으로 DB 조회를 일으킬 수 없음
    // 조회 중 오류가 나면 "블랙리스트에 있음"으로 취급 (확인 못 한 토큰은 통과시키지 않음: fail-closed)
    private boolean isBlacklisted(String token) {
        try {
            return blacklistService.isBlacklisted(token);
        } catch (RuntimeException e) {
            log.warn("Access Token 블랙리스트 확인 실패 → 인증하지 않음", e);
            return true;
        }
    }

    private String findCookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }
}
