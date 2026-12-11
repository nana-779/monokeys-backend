package com.green.keyboard_project.dto.product;

import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 캐시에 저장되는 목록 응답 DTO이므로 세터 없이 불변 리스트 복사본만 보관합니다. */
@Getter
@NoArgsConstructor
public class ProductListResponseDto {
    private List<ProductResponseDto> content = List.of();
    private int pageNumber;
    private int pageSize;
    private long totalElements;
    private int totalPages;

    @Builder
    public ProductListResponseDto(
            List<ProductResponseDto> content,
            int pageNumber,
            int pageSize,
            long totalElements,
            int totalPages
    ) {
        this.content = content == null || content.isEmpty()
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(content));
        this.pageNumber = pageNumber;
        this.pageSize = pageSize;
        this.totalElements = totalElements;
        this.totalPages = totalPages;
    }
}
