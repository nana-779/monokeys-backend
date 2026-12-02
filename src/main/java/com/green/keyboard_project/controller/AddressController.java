package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.address.AddressResponse;
import com.green.keyboard_project.dto.address.AddressSaveRequest;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.service.AddressService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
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

    /** 새 배송지 등록 (POST /api/users/me/addresses) */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AddressResponse> createAddress(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody AddressSaveRequest request
    ) {
        return ApiResponse.ok(addressService.createAddress(requireUserId(userId), request));
    }

    /** 기존 배송지 수정 (PATCH /api/users/me/addresses/{addressId}) */
    @PatchMapping("/{addressId}")
    public ApiResponse<AddressResponse> updateAddress(
            @AuthenticationPrincipal Integer userId,
            @PathVariable int addressId,
            @Valid @RequestBody AddressSaveRequest request
    ) {
        return ApiResponse.ok(addressService.updateAddress(requireUserId(userId), addressId, request));
    }

    /** 기본 배송지 변경 (PATCH /api/users/me/addresses/{addressId}/default) */
    @PatchMapping("/{addressId}/default")
    public ApiResponse<AddressResponse> setDefaultAddress(
            @AuthenticationPrincipal Integer userId,
            @PathVariable int addressId
    ) {
        return ApiResponse.ok(addressService.setDefaultAddress(requireUserId(userId), addressId));
    }

    /** 배송지 삭제 (DELETE /api/users/me/addresses/{addressId}) */
    @DeleteMapping("/{addressId}")
    public ApiResponse<Void> deleteAddress(
            @AuthenticationPrincipal Integer userId,
            @PathVariable int addressId
    ) {
        addressService.deleteAddress(requireUserId(userId), addressId);
        return ApiResponse.ok();
    }

    private int requireUserId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인 정보를 다시 확인해 주세요.");
        }
        return userId;
    }
}
