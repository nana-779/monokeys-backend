package com.green.keyboard_project.dto.auth;

// CSRF 토큰 응답: 프론트가 headerName 헤더에 token을 담아 보냄
public record CsrfTokenResponse(String headerName, String token) {
}
