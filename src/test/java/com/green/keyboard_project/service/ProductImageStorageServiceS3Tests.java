package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ProductImageStorageServiceS3Tests {

    @TempDir
    Path tempDir;

    @Test
    void s3ModeChecksS3RegardlessOfLegacyUrlPrefix() {
        S3Client s3Client = mock(S3Client.class);
        ProductImageStorageService storage = new ProductImageStorageService(
                tempDir.resolve("products").toString(),
                tempDir.resolve("custom-keycaps").toString(),
                tempDir.resolve("reviews").toString(),
                "http://localhost:8080",
                "monokeys-bucket",
                "ap-northeast-2",
                "https://monokeys-bucket.s3.ap-northeast-2.amazonaws.com",
                s3Client
        );

        String filename = UUID.randomUUID() + ".png";
        given(s3Client.headObject(any(HeadObjectRequest.class)))
                .willReturn(HeadObjectResponse.builder()
                        .metadata(Map.of("uploader-user-id", "10"))
                        .build());
        given(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .willReturn(DeleteObjectResponse.builder().build());

        // 타인(20번)은 S3에 실제 존재하는 파일을 403으로 차단해야 하며 로컬 부재로 false 통과하지 않는다
        assertThatThrownBy(() -> storage.assertTempImageOwnedByIfPresent("/uploads/custom-keycaps/", filename, 20))
                .isInstanceOf(AuthorizationFailureException.class);

        // 본인(10번)은 구버전/로컬 URL 형식이라도 S3 파일로 인식해 소유권 통과 및 S3 삭제가 동작한다
        assertThat(storage.assertTempImageOwnedByIfPresent("/uploads/custom-keycaps/", filename, 10)).isTrue();
        storage.deleteByUrl("http://localhost:8080/uploads/custom-keycaps/" + filename);
        verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    }
}
