package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.exceptions.InvalidProductImageException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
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

    private final String s3Bucket;
    private final String s3BaseUrl;
    private final S3Client s3Client;

    public ProductImageStorageService(
            String directory,
            String customKeycapDirectory,
            String reviewDirectory,
            String publicBaseUrl
    ) {
        this(directory, customKeycapDirectory, reviewDirectory, publicBaseUrl, "", "ap-northeast-2", "");
    }

    @Autowired
    public ProductImageStorageService(
            @Value("${app.upload.directory:./uploads/products}") String directory,
            @Value("${app.upload.custom-keycap-directory:./uploads/custom-keycaps}") String customKeycapDirectory,
            @Value("${app.upload.review-directory:./uploads/reviews}") String reviewDirectory,
            @Value("${app.upload.public-base-url:http://localhost:8080}") String publicBaseUrl,
            @Value("${app.upload.s3.bucket:}") String s3Bucket,
            @Value("${app.upload.s3.region:ap-northeast-2}") String s3Region,
            @Value("${app.upload.s3.base-url:}") String s3BaseUrl
    ) {
        this(directory, customKeycapDirectory, reviewDirectory, publicBaseUrl, s3Bucket, s3Region, s3BaseUrl, null);
    }

    ProductImageStorageService(
            String directory,
            String customKeycapDirectory,
            String reviewDirectory,
            String publicBaseUrl,
            String s3Bucket,
            String s3Region,
            String s3BaseUrl,
            S3Client customS3Client
    ) {
        this.uploadDirectory = Path.of(directory).toAbsolutePath().normalize();
        this.customKeycapDirectory = Path.of(customKeycapDirectory).toAbsolutePath().normalize();
        this.reviewDirectory = Path.of(reviewDirectory).toAbsolutePath().normalize();
        this.publicBaseUrl = publicBaseUrl.replaceAll("/$", "");
        this.s3Bucket = s3Bucket == null ? "" : s3Bucket.trim();

        if (this.s3Bucket.isEmpty()) {
            this.s3BaseUrl = "";
            this.s3Client = null;
        } else {
            String resolvedBase = (s3BaseUrl != null && !s3BaseUrl.isBlank())
                    ? s3BaseUrl.trim()
                    : "https://" + this.s3Bucket + ".s3." + s3Region + ".amazonaws.com";
            this.s3BaseUrl = resolvedBase.replaceAll("/$", "");
            this.s3Client = customS3Client != null
                    ? customS3Client
                    : S3Client.builder()
                            .region(Region.of(s3Region))
                            .build();
        }
    }

    private boolean isS3Enabled() {
        return s3Client != null && !s3Bucket.isEmpty();
    }

    private String activeBaseUrl() {
        return isS3Enabled() ? s3BaseUrl : publicBaseUrl;
    }

    public String store(MultipartFile file) {
        return storeInto(
                file,
                uploadDirectory,
                PRODUCTS_PREFIX,
                PRODUCT_MAX_SIZE,
                "이미지 용량은 5MB 이하만 업로드할 수 있습니다.",
                null
        );
    }

    public String storeCustomKeycap(MultipartFile file, int uploaderUserId) {
        return storeInto(
                file,
                customKeycapDirectory,
                CUSTOM_KEYCAPS_PREFIX,
                CUSTOM_KEYCAP_MAX_SIZE,
                "커스텀 키캡 이미지는 10MB 이하만 업로드할 수 있습니다.",
                uploaderUserId
        );
    }

    /** 리뷰 첨부 이미지를 저장하고 공개 URL을 반환합니다. */
    public String storeReviewImage(MultipartFile file, int uploaderUserId) {
        return storeInto(
                file,
                reviewDirectory,
                REVIEWS_PREFIX,
                REVIEW_MAX_SIZE,
                "리뷰 이미지는 5MB 이하만 업로드할 수 있습니다.",
                uploaderUserId
        );
    }

    private String storeInto(
            MultipartFile file,
            Path targetDir,
            String urlPrefix,
            long maxSizeBytes,
            String tooLargeMessage,
            Integer uploaderUserId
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
            String filename = UUID.randomUUID() + "." + extension;
            if (isS3Enabled()) {
                String key = toS3Key(urlPrefix, filename);
                String canonicalMime = mimeFor(extension);
                String cacheControl = CUSTOM_KEYCAPS_PREFIX.equals(urlPrefix)
                        ? "private, max-age=2592000"
                        : "public, max-age=2592000";
                try {
                    PutObjectRequest.Builder putBuilder = PutObjectRequest.builder()
                            .bucket(s3Bucket)
                            .key(key)
                            .contentType(canonicalMime)
                            .cacheControl(cacheControl);
                    if (uploaderUserId != null) {
                        putBuilder.metadata(Map.of("uploader-user-id", String.valueOf(uploaderUserId)));
                    }
                    s3Client.putObject(putBuilder.build(), RequestBody.fromBytes(bytes));
                    return s3BaseUrl + urlPrefix + filename;
                } catch (SdkException e) {
                    throw new IllegalStateException("이미지를 S3에 저장할 수 없습니다.", e);
                }
            }
            Files.createDirectories(targetDir);
            Files.write(targetDir.resolve(filename), bytes);
            if (uploaderUserId != null) {
                Path ownerFile = ownerMetadataFile(targetDir, filename);
                Files.createDirectories(ownerFile.getParent());
                Files.writeString(ownerFile, String.valueOf(uploaderUserId));
            }
            return publicBaseUrl + urlPrefix + filename;
        } catch (IOException e) {
            throw new IllegalStateException("이미지를 저장할 수 없습니다.", e);
        }
    }

    public void deleteByUrl(String url) {
        if (url == null) return;
        Path baseDir;
        String matchedPrefix;
        if (url.contains(PRODUCTS_PREFIX)) {
            baseDir = uploadDirectory;
            matchedPrefix = PRODUCTS_PREFIX;
        } else if (url.contains(CUSTOM_KEYCAPS_PREFIX)) {
            baseDir = customKeycapDirectory;
            matchedPrefix = CUSTOM_KEYCAPS_PREFIX;
        } else if (url.contains(REVIEWS_PREFIX)) {
            baseDir = reviewDirectory;
            matchedPrefix = REVIEWS_PREFIX;
        } else {
            return;
        }
        String filename = url.substring(url.lastIndexOf('/') + 1);
        if (!filename.matches(UUID_IMAGE_PATTERN)) return;
        if (isS3Enabled()) {
            try {
                s3Client.deleteObject(DeleteObjectRequest.builder()
                        .bucket(s3Bucket)
                        .key(toS3Key(matchedPrefix, filename))
                        .build());
                return;
            } catch (SdkException e) {
                throw new IllegalStateException("기존 이미지를 S3에서 삭제할 수 없습니다.", e);
            }
        }
        try {
            Path target = baseDir.resolve(filename).normalize();
            if (target.startsWith(baseDir)) {
                Files.deleteIfExists(target);
            }
            Files.deleteIfExists(ownerMetadataFile(baseDir, filename));
        } catch (IOException e) {
            throw new IllegalStateException("기존 이미지를 삭제할 수 없습니다.", e);
        }
    }

    /**
     * 임시 업로드 이미지(커스텀 키캡·리뷰)가 실제로 존재할 경우 업로더가 요청자와 일치하는지 검증합니다.
     * 파일이 없으면 false를 반환하고, 존재하지만 업로더가 다르거나 소유자 정보가 없으면 403 예외를 발생시킵니다.
     */
    public boolean assertTempImageOwnedByIfPresent(String urlPrefix, String filename, int userId) {
        Path baseDir = directoryForPrefix(urlPrefix);
        if (baseDir == null || filename == null || !filename.matches(UUID_IMAGE_PATTERN)) {
            return false;
        }
        if (isS3Enabled()) {
            try {
                var head = s3Client.headObject(HeadObjectRequest.builder()
                        .bucket(s3Bucket)
                        .key(toS3Key(urlPrefix, filename))
                        .build());
                String owner = head.metadata().get("uploader-user-id");
                if (!String.valueOf(userId).equals(owner)) {
                    throw new AuthorizationFailureException("본인이 업로드한 이미지만 삭제하거나 사용할 수 있습니다.");
                }
                return true;
            } catch (NoSuchKeyException e) {
                return false;
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    return false;
                }
                throw new IllegalStateException("업로드 이미지 소유자 확인 중 S3 오류가 발생했습니다.", e);
            } catch (SdkException e) {
                throw new IllegalStateException("업로드 이미지 소유자 확인 중 S3 오류가 발생했습니다.", e);
            }
        }
        Path target = baseDir.resolve(filename).normalize();
        if (!target.startsWith(baseDir) || !Files.isRegularFile(target)) {
            return false;
        }
        Path ownerFile = ownerMetadataFile(baseDir, filename);
        String owner = null;
        if (Files.isRegularFile(ownerFile)) {
            try {
                owner = Files.readString(ownerFile).trim();
            } catch (IOException e) {
                throw new IllegalStateException("업로드 이미지 소유자 정보를 읽을 수 없습니다.", e);
            }
        }
        if (!String.valueOf(userId).equals(owner)) {
            throw new AuthorizationFailureException("본인이 업로드한 이미지만 삭제하거나 사용할 수 있습니다.");
        }
        return true;
    }

    public String customKeycapImageUrl(String filename) {
        return activeBaseUrl() + CUSTOM_KEYCAPS_PREFIX + filename;
    }

    public void deleteCustomKeycapOwnerMetadata(String filename) {
        if (filename == null || !filename.matches(UUID_IMAGE_PATTERN)) {
            return;
        }
        try {
            Files.deleteIfExists(ownerMetadataFile(customKeycapDirectory, filename));
        } catch (IOException ignored) {
        }
    }

    private Path directoryForPrefix(String urlPrefix) {
        if (CUSTOM_KEYCAPS_PREFIX.equals(urlPrefix)) {
            return customKeycapDirectory;
        }
        if (REVIEWS_PREFIX.equals(urlPrefix)) {
            return reviewDirectory;
        }
        if (PRODUCTS_PREFIX.equals(urlPrefix)) {
            return uploadDirectory;
        }
        return null;
    }

    private Path ownerMetadataFile(Path targetDir, String filename) {
        String folderName = targetDir.getFileName() != null ? targetDir.getFileName().toString() : "uploads";
        return targetDir.resolveSibling(".upload-owners").resolve(folderName).resolve(filename).normalize();
    }

    /** 업로드된 리뷰 이미지 URL의 형식과 실제 파일 존재 여부를 검증하고 정규화 URL을 반환합니다. */
    public String normalizeAndVerifyReviewImageUrl(String rawUrl) {
        return normalizeAndVerifyImageUrl(
                rawUrl,
                REVIEWS_PREFIX,
                reviewDirectory,
                "유효하지 않은 리뷰 이미지 경로입니다.",
                "업로드된 리뷰 이미지 파일을 찾을 수 없습니다.",
                "리뷰 이미지 확인 중 S3 오류가 발생했습니다."
        );
    }

    /** 업로드된 커스텀 키캡 이미지 URL의 형식·파일 존재·업로더 본인 여부를 검증하고 정규화 URL을 반환합니다. */
    public String normalizeAndVerifyCustomKeycapImageUrl(String rawUrl, int uploaderUserId) {
        String verifiedUrl = normalizeAndVerifyImageUrl(
                rawUrl,
                CUSTOM_KEYCAPS_PREFIX,
                customKeycapDirectory,
                "유효하지 않은 커스텀 키캡 이미지 경로입니다.",
                "업로드된 커스텀 키캡 이미지 파일을 찾을 수 없습니다.",
                "커스텀 키캡 이미지 확인 중 S3 오류가 발생했습니다."
        );
        String filename = extractCustomKeycapFilename(verifiedUrl)
                .orElseThrow(() -> new InvalidProductImageException("유효하지 않은 커스텀 키캡 이미지 경로입니다."));
        assertTempImageOwnedByIfPresent(CUSTOM_KEYCAPS_PREFIX, filename, uploaderUserId);
        return customKeycapImageUrl(filename);
    }

    private String normalizeAndVerifyImageUrl(
            String rawUrl,
            String urlPrefix,
            Path targetDir,
            String invalidPathMessage,
            String notFoundMessage,
            String s3ErrorMessage
    ) {
        String filename = extractImageFilename(rawUrl, urlPrefix)
                .orElseThrow(() -> new InvalidProductImageException(invalidPathMessage));
        if (isS3Enabled()) {
            try {
                s3Client.headObject(HeadObjectRequest.builder()
                        .bucket(s3Bucket)
                        .key(toS3Key(urlPrefix, filename))
                        .build());
                return s3BaseUrl + urlPrefix + filename;
            } catch (NoSuchKeyException e) {
                throw new InvalidProductImageException(notFoundMessage);
            } catch (S3Exception e) {
                if (e.statusCode() == 404) {
                    throw new InvalidProductImageException(notFoundMessage);
                }
                throw new IllegalStateException(s3ErrorMessage, e);
            } catch (SdkException e) {
                throw new IllegalStateException(s3ErrorMessage, e);
            }
        }
        Path target = targetDir.resolve(filename).normalize();
        if (!target.startsWith(targetDir) || !Files.isRegularFile(target)) {
            throw new InvalidProductImageException(notFoundMessage);
        }
        return publicBaseUrl + urlPrefix + filename;
    }

    /** URL 문자열이 서버 리뷰 이미지 경로 규격과 일치하면 파일명을 추출합니다. */
    public Optional<String> extractReviewFilename(String rawUrl) {
        return extractImageFilename(rawUrl, REVIEWS_PREFIX);
    }

    /** URL 문자열이 서버 커스텀 키캡 이미지 경로 규격과 일치하면 파일명을 추출합니다. */
    public Optional<String> extractCustomKeycapFilename(String rawUrl) {
        return extractImageFilename(rawUrl, CUSTOM_KEYCAPS_PREFIX);
    }

    private Optional<String> extractImageFilename(String rawUrl, String urlPrefix) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawUrl.trim();
        String filename;
        if (isS3Enabled() && trimmed.startsWith(s3BaseUrl + urlPrefix)) {
            filename = trimmed.substring((s3BaseUrl + urlPrefix).length());
        } else if (trimmed.startsWith(publicBaseUrl + urlPrefix)) {
            filename = trimmed.substring((publicBaseUrl + urlPrefix).length());
        } else if (trimmed.startsWith(urlPrefix)) {
            filename = trimmed.substring(urlPrefix.length());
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
        return activeBaseUrl() + REVIEWS_PREFIX + filename;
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

    public boolean isS3StorageEnabled() {
        return isS3Enabled();
    }

    /** S3에 저장된 오래된 커스텀 키캡 이미지 키 목록을 조회해 유예 기간이 지난 미참조 파일을 정리할 수 있도록 지원합니다. */
    public java.util.List<S3Object> listCustomKeycapObjectsInS3() {
        if (!isS3Enabled()) return java.util.List.of();
        String prefix = CUSTOM_KEYCAPS_PREFIX.substring(1);
        java.util.List<S3Object> objects = new java.util.ArrayList<>();
        String continuationToken = null;
        do {
            ListObjectsV2Request.Builder req = ListObjectsV2Request.builder()
                    .bucket(s3Bucket)
                    .prefix(prefix);
            if (continuationToken != null) {
                req.continuationToken(continuationToken);
            }
            ListObjectsV2Response res = s3Client.listObjectsV2(req.build());
            objects.addAll(res.contents());
            continuationToken = Boolean.TRUE.equals(res.isTruncated()) ? res.nextContinuationToken() : null;
        } while (continuationToken != null);
        return objects;
    }

    public boolean deleteCustomKeycapObjectInS3(String key) {
        if (!isS3Enabled() || key == null || !key.startsWith(CUSTOM_KEYCAPS_PREFIX.substring(1))) {
            return false;
        }
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(s3Bucket)
                .key(key)
                .build());
        return true;
    }

    private String toS3Key(String urlPrefix, String filename) {
        String normalizedPrefix = urlPrefix.startsWith("/") ? urlPrefix.substring(1) : urlPrefix;
        return normalizedPrefix + filename;
    }
}
