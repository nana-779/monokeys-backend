package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.auth.CsrfTokenResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// ETC-005 CSRF 토큰 발급
@RestController
@RequestMapping("/api/auth")
public class CsrfController {

    // 프론트가 처음 뜰 때 한 번 호출
    // 토큰을 꺼내는 순간 XSRF-TOKEN 쿠키가 응답에 실리고,
    // 프론트가 쿠키를 직접 읽지 못하는 환경을 위해 본문에도 같은 토큰을 담음
    @GetMapping("/csrf")
    public ApiResponse<CsrfTokenResponse> csrf(CsrfToken token) {
        return ApiResponse.ok(new CsrfTokenResponse(token.getHeaderName(), token.getToken()));
    }
}
