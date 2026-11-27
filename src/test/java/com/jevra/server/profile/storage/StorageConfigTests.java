package com.jevra.server.profile.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;

class StorageConfigTests {

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StorageConfig.class);

    @Test
    void 기본값은_local_저장소() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ProfileFileStorage.class);
            assertThat(context.getBean(ProfileFileStorage.class)).isInstanceOf(LocalProfileFileStorage.class);
            assertThat(context).doesNotHaveBean(S3Client.class);
        });
    }

    @Test
    void s3로_설정하면_S3_저장소를_쓴다() {
        runner.withPropertyValues(
                        "jevra.storage.type=s3",
                        "jevra.storage.s3-bucket=skala-2026-finalproj-p3-4",
                        "jevra.storage.s3-region=ap-northeast-2")
                .run(context -> {
                    assertThat(context).hasSingleBean(ProfileFileStorage.class);
                    assertThat(context.getBean(ProfileFileStorage.class)).isInstanceOf(S3ProfileFileStorage.class);
                    assertThat(context).hasSingleBean(S3Client.class);
                });
    }

    @Test
    void s3인데_버킷이_없으면_시작하지_않는다() {
        runner.withPropertyValues("jevra.storage.type=s3", "jevra.storage.s3-region=ap-northeast-2")
                .run(context -> assertThat(context).hasFailed());
    }
}
