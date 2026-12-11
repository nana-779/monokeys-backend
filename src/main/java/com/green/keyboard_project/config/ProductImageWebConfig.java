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
    // 업로드 이미지(상품·리뷰)는 UUID 파일명으로 저장되므로 브라우저와 공유 캐시에 장기 캐시를 적용합니다.
    private static final CacheControl PUBLIC_UPLOAD_CACHE_CONTROL =
            CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic().immutable();
    // 사용자가 업로드한 커스텀 키캡 이미지는 공용 CDN/프록시에 공유되지 않도록 브라우저 전용(private) 캐시만 허용합니다.
    private static final CacheControl PRIVATE_UPLOAD_CACHE_CONTROL =
            CacheControl.maxAge(30, TimeUnit.DAYS).cachePrivate().immutable();

    private final ProductImageStorageService imageStorageService;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registerDirectory(
                registry,
                "/uploads/products/**",
                imageStorageService.getUploadDirectory(),
                PUBLIC_UPLOAD_CACHE_CONTROL
        );
        registerDirectory(
                registry,
                "/uploads/custom-keycaps/**",
                imageStorageService.getCustomKeycapDirectory(),
                PRIVATE_UPLOAD_CACHE_CONTROL
        );
        registerDirectory(
                registry,
                "/uploads/reviews/**",
                imageStorageService.getReviewDirectory(),
                PUBLIC_UPLOAD_CACHE_CONTROL
        );
    }

    private void registerDirectory(
            ResourceHandlerRegistry registry,
            String pattern,
            Path directory,
            CacheControl cacheControl
    ) {
        String location = directory.toUri().toString();
        if (!location.endsWith("/")) location += "/";
        registry.addResourceHandler(pattern)
                .addResourceLocations(location)
                .setCacheControl(cacheControl);
    }
}
