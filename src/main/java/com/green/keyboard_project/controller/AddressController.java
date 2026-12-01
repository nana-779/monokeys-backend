package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.address.AddressResponse;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.service.AddressService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 로그인 회원의 다중 배송지 조회·추가·수정·삭제·기본 배송지 변경 API
 */
@RestController
@RequestMapping("/api/users/me/addresses")
@RequiredArgsConstructor
public class AddressController {

    private final AddressService addressService;

    /** 내 배송지 목록 조회 (GET /api/users/me/addresses) */
    @GetMapping
    public ApiResponse<List<AddressResponse>> getMyAddresses(@AuthenticationPrincipal Integer userId) {
        return ApiResponse.ok(addressService.getMyAddresses(requireUserId(userId)));
    }

    private int requireUserId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인 정보를 다시 확인해 주세요.");
        }
        return userId;
    }
}
