package com.green.keyboard_project.config;

import com.green.keyboard_project.service.ProductImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@Configuration
@RequiredArgsConstructor
public class ProductImageWebConfig implements WebMvcConfigurer {
    // 업로드 이미지(상품·커스텀 키캡·리뷰)는 UUID 파일명으로 저장되므로 브라우저 장기 캐시를 적용합니다.
    private static final CacheControl UPLOADED_IMAGE_CACHE_CONTROL =
            CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic().immutable();

    private final ProductImageStorageService imageStorageService;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registerDirectory(registry, "/uploads/products/**", imageStorageService.getUploadDirectory());
        registerDirectory(registry, "/uploads/custom-keycaps/**", imageStorageService.getCustomKeycapDirectory());
        registerDirectory(registry, "/uploads/reviews/**", imageStorageService.getReviewDirectory());
    }

    private void registerDirectory(ResourceHandlerRegistry registry, String pattern, Path directory) {
        String location = directory.toUri().toString();
        if (!location.endsWith("/")) location += "/";
        registry.addResourceHandler(pattern)
                .addResourceLocations(location)
                .setCacheControl(UPLOADED_IMAGE_CACHE_CONTROL);
    }
}
