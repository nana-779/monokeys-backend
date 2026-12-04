package com.green.keyboard_project.dto.category;

import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 캐시에 저장되는 카테고리 응답 DTO이므로 세터 없이 불변 리스트 복사본만 보관합니다. */
@Getter
@NoArgsConstructor
public class CategoryResponse {
    private String id;
    private String label;
    private String code;
    private List<SubCategoryDto> subcategories = List.of();

    @Builder
    public CategoryResponse(
            String id,
            String label,
            String code,
            List<SubCategoryDto> subcategories
    ) {
        this.id = id;
        this.label = label;
        this.code = code;
        this.subcategories = subcategories == null || subcategories.isEmpty()
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(subcategories));
    }

    @Getter
    @NoArgsConstructor
    public static class SubCategoryDto {
        private String id;
        private String name;

        @Builder
        public SubCategoryDto(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
