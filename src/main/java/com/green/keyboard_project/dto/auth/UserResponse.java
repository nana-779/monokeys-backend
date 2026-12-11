package com.green.keyboard_project.dto.auth;

import com.green.keyboard_project.entity.Address;
import com.green.keyboard_project.entity.User;

// 프론트에 보낼 사용자 정보 (비밀번호 등 민감 정보 제외)
public record UserResponse(
        int id,
        String email,
        String role,
        String name,
        String phoneNumber,
        String postalCode,
        String roadAddress,
        String detailAddress,
        // 비밀번호로 로그인하는 회원인지 (카카오 회원은 false)
        // 프론트가 비밀번호 변경 메뉴를 숨기고, 탈퇴 시 비밀번호 대신 안내 동의를 받을 때 사용
        boolean hasPassword) {

    public static UserResponse from(User user) {
        return from(user, null);
    }

    public static UserResponse from(User user, Address defaultAddress) {
        return new UserResponse(
                user.getUserId(),
                user.getEmail(),
                user.getRole().name(),
                user.getName(),
                user.getPhoneNumber(),
                defaultAddress != null ? defaultAddress.getPostalCode() : null,
                defaultAddress != null ? defaultAddress.getRoadAddress() : null,
                defaultAddress != null ? defaultAddress.getDetailAddress() : null,
                user.getPassword() != null && !user.getPassword().isBlank()
        );
    }
}
