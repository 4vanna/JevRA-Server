package com.jevra.server.profile.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

class S3ProfileFileStorageTests {

    static final String BUCKET = "skala-2026-finalproj-p3-4";

    S3Client s3 = mock(S3Client.class);
    S3ProfileFileStorage storage = new S3ProfileFileStorage(s3, BUCKET, "jevra-profile-files");

    @Test
    @SuppressWarnings("unchecked")
    void 버킷의_prefix_아래_직원별_경로로_저장한다() {
        String key = storage.save("V001", "file_01", "# 경력".getBytes(StandardCharsets.UTF_8));

        assertThat(key).isEqualTo("jevra-profile-files/V001/file_01.md");
        ArgumentCaptor<Consumer<PutObjectRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(s3).putObject(captor.capture(), any(RequestBody.class));
        PutObjectRequest.Builder builder = PutObjectRequest.builder();
        captor.getValue().accept(builder);
        PutObjectRequest request = builder.build();
        assertThat(request.bucket()).isEqualTo(BUCKET);
        assertThat(request.key()).isEqualTo(key);
        assertThat(request.contentType()).isEqualTo("text/markdown; charset=UTF-8");
    }

    @Test
    @SuppressWarnings("unchecked")
    void 키로_읽고_없으면_ProfileFileNotFoundException() {
        byte[] content = "# 경력".getBytes(StandardCharsets.UTF_8);
        when(s3.getObjectAsBytes(any(Consumer.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), content))
                .thenThrow(NoSuchKeyException.builder().build());

        String key = "jevra-profile-files/V001/file_01.md";
        assertThat(storage.load(key)).isEqualTo(content);
        assertThatThrownBy(() -> storage.load(key)).isInstanceOf(ProfileFileNotFoundException.class);

        ArgumentCaptor<Consumer<GetObjectRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(s3, org.mockito.Mockito.times(2)).getObjectAsBytes(captor.capture());
        GetObjectRequest.Builder builder = GetObjectRequest.builder();
        captor.getValue().accept(builder);
        assertThat(builder.build().bucket()).isEqualTo(BUCKET);
        assertThat(builder.build().key()).isEqualTo(key);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 키로_지운다() {
        String key = "jevra-profile-files/V001/file_01.md";
        storage.delete(key);

        ArgumentCaptor<Consumer<DeleteObjectRequest.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(s3).deleteObject(captor.capture());
        DeleteObjectRequest.Builder builder = DeleteObjectRequest.builder();
        captor.getValue().accept(builder);
        assertThat(builder.build().bucket()).isEqualTo(BUCKET);
        assertThat(builder.build().key()).isEqualTo(key);
    }

    @Test
    void 다른_prefix의_키는_S3를_호출하지_않고_거부한다() {
        assertThatThrownBy(() -> storage.load("other/V001/file_01.md"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.delete("jevra-profile-files/../x.md"))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(s3);
    }
}
