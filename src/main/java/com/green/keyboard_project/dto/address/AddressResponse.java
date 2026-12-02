package com.green.keyboard_project.dto.address;

import com.green.keyboard_project.entity.Address;

/**
 * 회원 배송지 응답 DTO
 */
public record AddressResponse(
        int addressId,
        String addressAlias,
        String recipientName,
        String recipientPhone,
        String postalCode,
        String roadAddress,
        String detailAddress,
        boolean isDefault
) {
    public static AddressResponse from(Address address) {
        return new AddressResponse(
                address.getAddressId(),
                address.getAddressAlias(),
                address.getRecipientName(),
                address.getRecipientPhone(),
                address.getPostalCode(),
                address.getRoadAddress(),
                address.getDetailAddress(),
                address.isDefault()
        );
    }
}
