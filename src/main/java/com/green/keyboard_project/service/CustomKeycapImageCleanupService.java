package com.green.keyboard_project.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 장바구니에 연결되지 못한 커스텀 키캡 업로드 고아 이미지를 정리합니다.
 * 추후 OrderItem에 customDesignData가 연동되면 주문 참조 여부도 함께 확인하도록 확장합니다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomKeycapImageCleanupService {

    private static final String CUSTOM_KEYCAPS_PREFIX = "/uploads/custom-keycaps/";
    private static final Pattern UUID_IMAGE_FILENAME =
            Pattern.compile("^[0-9a-fA-F-]{36}\\.(jpg|png|webp)$");

    private final ProductImageStorageService imageStorageService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @PersistenceContext
    private EntityManager entityManager;

    @Value("${app.upload.custom-keycap-orphan-grace-minutes:60}")
    private long orphanGraceMinutes;

    @Value("${app.upload.custom-keycap-cleanup-enabled:true}")
    private boolean cleanupEnabled = true;

    /**
     * 장바구니(cart_item.custom_design_data)에 참조되지 않고 본인이 업로드한 커스텀 키캡 이미지를 즉시 삭제합니다.
     */
    @Transactional(readOnly = true)
    public boolean deleteIfUnreferenced(int userId, String imageUrl) {
        Optional<String> filenameOpt = extractCustomKeycapFilename(imageUrl);
        if (filenameOpt.isEmpty()) {
            return false;
        }
        String filename = filenameOpt.get();
        if (isReferenced(filename)) {
            return false;
        }
        if (!imageStorageService.assertTempImageOwnedByIfPresent(CUSTOM_KEYCAPS_PREFIX, filename, imageUrl, userId)) {
            return false;
        }
        imageStorageService.deleteByUrl(imageStorageService.customKeycapImageUrl(filename));
        return true;
    }

    /**
     * 유예 시간(기본 60분)이 지난 미참조 고아 커스텀 키캡 이미지 파일을 주기적으로 정리합니다.
     */
    @Scheduled(
            initialDelayString = "${app.upload.custom-keycap-cleanup-initial-delay-ms:3600000}",
            fixedDelayString = "${app.upload.custom-keycap-cleanup-interval-ms:3600000}"
    )
    @Transactional(readOnly = true)
    public int cleanupOrphanFiles() {
        if (!cleanupEnabled) return 0;
        return cleanupOrphanFilesOlderThan(Duration.ofMinutes(Math.max(0, orphanGraceMinutes)));
    }

    @Transactional(readOnly = true)
    public int cleanupOrphanFilesOlderThan(Duration gracePeriod) {
        if (imageStorageService.isS3StorageEnabled()) {
            return cleanupS3OrphanFilesOlderThan(gracePeriod);
        }
        Path directory = imageStorageService.getCustomKeycapDirectory();
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(gracePeriod);
        int deletedCount = 0;

        try (var stream = Files.list(directory)) {
            for (Path file : stream.toList()) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String filename = file.getFileName().toString();
                if (!UUID_IMAGE_FILENAME.matcher(filename).matches()) {
                    continue;
                }
                Instant lastModified = Files.getLastModifiedTime(file).toInstant();
                if (lastModified.isAfter(cutoff)) {
                    continue;
                }
                if (isReferenced(filename)) {
                    continue;
                }
                if (Files.deleteIfExists(file)) {
                    imageStorageService.deleteCustomKeycapOwnerMetadata(filename);
                    deletedCount++;
                }
            }
        } catch (IOException e) {
            log.warn("커스텀 키캡 고아 이미지 정리 중 오류가 발생했습니다.", e);
        }

        if (deletedCount > 0) {
            log.info("커스텀 키캡 고아 이미지 {}건을 정리했습니다.", deletedCount);
        }
        return deletedCount;
    }

    private int cleanupS3OrphanFilesOlderThan(Duration gracePeriod) {
        Instant cutoff = Instant.now().minus(gracePeriod);
        int deletedCount = 0;
        try {
            for (var obj : imageStorageService.listCustomKeycapObjectsInS3()) {
                String key = obj.key();
                String filename = key.substring(key.lastIndexOf('/') + 1);
                if (!UUID_IMAGE_FILENAME.matcher(filename).matches()) {
                    continue;
                }
                Instant lastModified = obj.lastModified();
                if (lastModified != null && lastModified.isAfter(cutoff)) {
                    continue;
                }
                if (isReferenced(filename)) {
                    continue;
                }
                if (imageStorageService.deleteCustomKeycapObjectInS3(key)) {
                    deletedCount++;
                }
            }
        } catch (RuntimeException e) {
            log.warn("S3 커스텀 키캡 고아 이미지 정리 중 오류가 발생했습니다.", e);
        }
        if (deletedCount > 0) {
            log.info("S3 커스텀 키캡 고아 이미지 {}건을 정리했습니다.", deletedCount);
        }
        return deletedCount;
    }

    private boolean isReferenced(String filename) {
        String pattern = "%" + filename + "%";
        // 장바구니에 담겨 있는지 확인 (텍스트 필드의 문자열 위장 차단을 위해 이미지 URL 필드만 검사)
        List<String> cartDesigns = entityManager.createQuery(
                        "SELECT c.customDesignData FROM CartItem c WHERE c.customDesignData LIKE :pattern",
                        String.class
                )
                .setParameter("pattern", pattern)
                .getResultList();
        if (anyDesignReferencesImage(cartDesigns, filename)) {
            return true;
        }
        // 이미 결제/주문 완료된 주문 품목에 포함되어 있는지 확인
        List<String> orderDesigns = entityManager.createQuery(
                        "SELECT o.customDesignData FROM OrderItem o WHERE o.customDesignData LIKE :pattern",
                        String.class
                )
                .setParameter("pattern", pattern)
                .getResultList();
        return anyDesignReferencesImage(orderDesigns, filename);
    }

    private boolean anyDesignReferencesImage(List<String> designs, String targetFilename) {
        for (String designJson : designs) {
            if (designJson == null || designJson.isBlank()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(designJson);
                if (!root.isObject()) {
                    continue;
                }
                if (matchesImageField(root.path("previewImageUrl"), targetFilename)
                        || matchesImageField(root.path("printImageUrl"), targetFilename)) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private boolean matchesImageField(JsonNode urlNode, String targetFilename) {
        if (urlNode == null || !urlNode.isTextual()) {
            return false;
        }
        return extractCustomKeycapFilename(urlNode.asText())
                .map(targetFilename::equals)
                .orElse(false);
    }

    private Optional<String> extractCustomKeycapFilename(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            return Optional.empty();
        }
        String trimmed = imageUrl.trim();
        int hashIdx = trimmed.indexOf('#');
        if (hashIdx >= 0) {
            trimmed = trimmed.substring(0, hashIdx);
        }
        int queryIdx = trimmed.indexOf('?');
        if (queryIdx >= 0) {
            trimmed = trimmed.substring(0, queryIdx);
        }
        int prefixIdx = trimmed.lastIndexOf(CUSTOM_KEYCAPS_PREFIX);
        if (prefixIdx < 0 || trimmed.contains("/uploads/products/")) {
            return Optional.empty();
        }
        String filename = trimmed.substring(prefixIdx + CUSTOM_KEYCAPS_PREFIX.length());
        if (!UUID_IMAGE_FILENAME.matcher(filename).matches()) {
            return Optional.empty();
        }
        return Optional.of(filename);
    }
}
