package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.InvalidProductImageException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProductImageStorageService {
    private static final long PRODUCT_MAX_SIZE = 5L * 1024 * 1024;
    private static final long CUSTOM_KEYCAP_MAX_SIZE = 10L * 1024 * 1024;
    private static final long REVIEW_MAX_SIZE = 5L * 1024 * 1024;
    private static final String PRODUCTS_PREFIX = "/uploads/products/";
    private static final String CUSTOM_KEYCAPS_PREFIX = "/uploads/custom-keycaps/";
    private static final String REVIEWS_PREFIX = "/uploads/reviews/";
    private static final String UUID_IMAGE_PATTERN = "^[0-9a-fA-F-]{36}\\.(jpg|png|webp)$";

    private final Path uploadDirectory;
    private final Path customKeycapDirectory;
    private final Path reviewDirectory;
    private final String publicBaseUrl;

    public ProductImageStorageService(
            String directory,
            String customKeycapDirectory,
            String publicBaseUrl
    ) {
        this(directory, customKeycapDirectory, "./uploads/reviews", publicBaseUrl);
    }

    @Autowired
    public ProductImageStorageService(
            @Value("${app.upload.directory:./uploads/products}") String directory,
            @Value("${app.upload.custom-keycap-directory:./uploads/custom-keycaps}") String customKeycapDirectory,
            @Value("${app.upload.review-directory:./uploads/reviews}") String reviewDirectory,
            @Value("${app.upload.public-base-url:http://localhost:8080}") String publicBaseUrl
    ) {
        this.uploadDirectory = Path.of(directory).toAbsolutePath().normalize();
        this.customKeycapDirectory = Path.of(customKeycapDirectory).toAbsolutePath().normalize();
        this.reviewDirectory = Path.of(reviewDirectory).toAbsolutePath().normalize();
        this.publicBaseUrl = publicBaseUrl.replaceAll("/$", "");
    }

    public String store(MultipartFile file) {
        return storeInto(
                file,
                uploadDirectory,
                PRODUCTS_PREFIX,
                PRODUCT_MAX_SIZE,
                "이미지 용량은 5MB 이하만 업로드할 수 있습니다."
        );
    }

    public String storeCustomKeycap(MultipartFile file) {
        return storeInto(
                file,
                customKeycapDirectory,
                CUSTOM_KEYCAPS_PREFIX,
                CUSTOM_KEYCAP_MAX_SIZE,
                "커스텀 키캡 이미지는 10MB 이하만 업로드할 수 있습니다."
        );
    }

    /** 리뷰 첨부 이미지를 저장하고 공개 URL을 반환합니다. */
    public String storeReviewImage(MultipartFile file) {
        return storeInto(
                file,
                reviewDirectory,
                REVIEWS_PREFIX,
                REVIEW_MAX_SIZE,
                "리뷰 이미지는 5MB 이하만 업로드할 수 있습니다."
        );
    }

    private String storeInto(
            MultipartFile file,
            Path targetDir,
            String urlPrefix,
            long maxSizeBytes,
            String tooLargeMessage
    ) {
        if (file == null || file.isEmpty()) {
            throw new InvalidProductImageException("업로드할 이미지 파일이 비어 있습니다.");
        }
        if (file.getSize() > maxSizeBytes) {
            throw new InvalidProductImageException(tooLargeMessage);
        }
        String extension = extension(file.getOriginalFilename());
        String contentType = file.getContentType();
        if (extension == null || contentType == null || !contentType.equalsIgnoreCase(mimeFor(extension))) {
            throw new InvalidProductImageException("JPG, JPEG, PNG, WEBP 이미지 파일만 업로드할 수 있습니다.");
        }
        try {
            byte[] bytes = file.getBytes();
            if (!hasValidSignature(bytes, extension)) {
                throw new InvalidProductImageException("이미지 파일 형식이 올바르지 않습니다.");
            }
            Files.createDirectories(targetDir);
            String filename = UUID.randomUUID() + "." + extension;
            Files.write(targetDir.resolve(filename), bytes);
            return publicBaseUrl + urlPrefix + filename;
        } catch (IOException e) {
            throw new IllegalStateException("이미지를 저장할 수 없습니다.", e);
        }
    }

    public void deleteByUrl(String url) {
        if (url == null) return;
        Path baseDir;
        if (url.contains(PRODUCTS_PREFIX)) {
            baseDir = uploadDirectory;
        } else if (url.contains(CUSTOM_KEYCAPS_PREFIX)) {
            baseDir = customKeycapDirectory;
        } else if (url.contains(REVIEWS_PREFIX)) {
            baseDir = reviewDirectory;
        } else {
            return;
        }
        String filename = url.substring(url.lastIndexOf('/') + 1);
        if (!filename.matches(UUID_IMAGE_PATTERN)) return;
        try {
            Path target = baseDir.resolve(filename).normalize();
            if (target.startsWith(baseDir)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException e) {
            throw new IllegalStateException("기존 이미지를 삭제할 수 없습니다.", e);
        }
    }

    /** 업로드된 리뷰 이미지 URL의 형식과 실제 파일 존재 여부를 검증하고 정규화 URL을 반환합니다. */
    public String normalizeAndVerifyReviewImageUrl(String rawUrl) {
        String filename = extractReviewFilename(rawUrl)
                .orElseThrow(() -> new InvalidProductImageException("유효하지 않은 리뷰 이미지 경로입니다."));
        Path target = reviewDirectory.resolve(filename).normalize();
        if (!target.startsWith(reviewDirectory) || !Files.isRegularFile(target)) {
            throw new InvalidProductImageException("업로드된 리뷰 이미지 파일을 찾을 수 없습니다.");
        }
        return publicBaseUrl + REVIEWS_PREFIX + filename;
    }

    /** URL 문자열이 서버 리뷰 이미지 경로 규격과 일치하면 파일명을 추출합니다. */
    public Optional<String> extractReviewFilename(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawUrl.trim();
        String expectedFullPrefix = publicBaseUrl + REVIEWS_PREFIX;
        String filename;
        if (trimmed.startsWith(expectedFullPrefix)) {
            filename = trimmed.substring(expectedFullPrefix.length());
        } else if (trimmed.startsWith(REVIEWS_PREFIX)) {
            filename = trimmed.substring(REVIEWS_PREFIX.length());
        } else {
            return Optional.empty();
        }
        if (!filename.matches(UUID_IMAGE_PATTERN)) {
            return Optional.empty();
        }
        return Optional.of(filename);
    }

    /** 저장 파일명을 외부 접근용 리뷰 이미지 URL로 변환합니다. */
    public String reviewImageUrl(String filename) {
        return publicBaseUrl + REVIEWS_PREFIX + filename;
    }

    public Path getUploadDirectory() {
        return uploadDirectory;
    }

    public Path getCustomKeycapDirectory() {
        return customKeycapDirectory;
    }

    public Path getReviewDirectory() {
        return reviewDirectory;
    }

    private String extension(String originalFilename) {
        String extension = StringUtils.getFilenameExtension(originalFilename);
        if (extension == null) return null;
        extension = extension.toLowerCase(Locale.ROOT);
        return switch (extension) {
            case "jpeg" -> "jpg";
            case "jpg", "png", "webp" -> extension;
            default -> null;
        };
    }

    private String mimeFor(String extension) {
        return switch (extension) {
            case "jpg" -> "image/jpeg";
            case "png" -> "image/png";
            default -> "image/webp";
        };
    }

    private boolean hasValidSignature(byte[] bytes, String extension) {
        if (extension.equals("jpg")) {
            return bytes.length >= 3 && (bytes[0] & 255) == 0xff && (bytes[1] & 255) == 0xd8 && (bytes[2] & 255) == 0xff;
        }
        if (extension.equals("png")) {
            byte[] signature = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
            if (bytes.length < signature.length) return false;
            for (int i = 0; i < signature.length; i++) if (bytes[i] != signature[i]) return false;
            return true;
        }
        return bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }
}
