package com.green.keyboard_project.dto.review;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** 리뷰 수정 요청 DTO (별점은 수정 불가이므로 변경 시도를 거절합니다) */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ReviewUpdateRequest {

    private Integer rating;

    @NotBlank(message = "리뷰 내용을 입력해 주세요.")
    @Size(max = 1000, message = "리뷰 내용은 1000자 이하로 입력해 주세요.")
    private String content;

    private List<String> imageUrls;
}
