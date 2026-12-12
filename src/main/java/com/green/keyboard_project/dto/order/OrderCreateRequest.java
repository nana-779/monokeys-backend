package com.green.keyboard_project.dto.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * 주문 생성 요청 DTO
 * - 클라이언트가 주문을 생성할 때 전달하는 데이터 모델입니다.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderCreateRequest {
    // 수령인 이름
    @NotBlank(message = "수령인 이름은 필수 입력값입니다.")
    @Size(max = 50, message = "수령인 이름은 50자 이하여야 합니다.")
    private String ordererName;

    // 수령인 연락처
    @NotBlank(message = "수령인 번호는 필수 입력값입니다.")
    @Size(max = 13, message = "전화번호 형식이 올바르지 않습니다.")
    @Pattern(regexp = "^010-?\\d{4}-?\\d{4}$", message = "수령인 전화번호는 010으로 시작하는 11자리 숫자여야 합니다.")
    private String ordererPhone;

    // 주문자 계정 이메일 (회원 식별용 필수값)
    @NotBlank(message = "주문자 이메일은 필수 입력값입니다.")
    @Email(message = "올바른 이메일 형식이 아닙니다.")
    private String ordererEmail;

    // 주문서에서 선택한 배송지입니다. 누락·공백과 DB 컬럼 길이 초과를 저장 전에 검사합니다.
    @NotBlank(message = "우편번호는 필수 입력값입니다.")
    @Size(max = 10, message = "우편번호는 10자 이하여야 합니다.")
    private String postalCode;

    @NotBlank(message = "도로명 주소는 필수 입력값입니다.")
    @Size(max = 255, message = "도로명 주소는 255자 이하여야 합니다.")
    private String roadAddress;

    @NotBlank(message = "상세 주소는 필수 입력값입니다.")
    @Size(max = 255, message = "상세 주소는 255자 이하여야 합니다.")
    private String detailAddress;

    @Size(max = 255)
    private String deliveryMemo;

    // 주문할 상품 및 수량 목록
    @NotEmpty(message = "주문 상품 목록은 비어 있을 수 없습니다.")
    @Valid
    private List<OrderItemRequest> items;
}
