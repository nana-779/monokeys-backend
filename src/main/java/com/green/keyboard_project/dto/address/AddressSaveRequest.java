package com.green.keyboard_project.dto.address;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.green.keyboard_project.dto.SignupRequest.PHONE_FORMAT_MESSAGE;
import static com.green.keyboard_project.dto.SignupRequest.PHONE_PATTERN;

/**
 * 회원 배송지 추가·수정 요청 DTO
 */
public record AddressSaveRequest(
        @NotBlank(message = "배송지 별칭을 입력해 주세요.")
        @Size(max = 50, message = "배송지 별칭은 50자 이하로 입력해 주세요.")
        String addressAlias,

        @NotBlank(message = "받는 분 이름을 입력해 주세요.")
        @Size(max = 50, message = "받는 분 이름은 50자 이하로 입력해 주세요.")
        String recipientName,

        @NotBlank(message = "연락처를 입력해 주세요.")
        @Pattern(regexp = PHONE_PATTERN, message = PHONE_FORMAT_MESSAGE)
        String recipientPhone,

        @NotBlank(message = "우편번호를 입력해 주세요.")
        @Pattern(regexp = "[0-9]{5}", message = "우편번호는 5자리 숫자로 입력해 주세요.")
        String postalCode,

        @NotBlank(message = "기본 주소를 입력해 주세요.")
        @Size(max = 255, message = "기본 주소는 255자 이하로 입력해 주세요.")
        String roadAddress,

        @NotBlank(message = "상세 주소를 입력해 주세요.")
        @Size(max = 255, message = "상세 주소는 255자 이하로 입력해 주세요.")
        String detailAddress,

        @JsonProperty("isDefault")
        Boolean isDefault
) {
}
