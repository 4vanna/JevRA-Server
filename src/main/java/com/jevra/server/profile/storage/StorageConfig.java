package com.jevra.server.profile.storage;

import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * jevra.storage.type에 따라 저장소 구현을 하나만 등록한다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfig {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "jevra.storage.type", havingValue = "s3")
    static class S3StorageConfig {

        @Bean(destroyMethod = "close")
        S3Client s3Client(StorageProperties properties) {
            // 자격증명·리전은 SDK 기본 체인. EKS IRSA는 AWS_ROLE_ARN, AWS_WEB_IDENTITY_TOKEN_FILE, AWS_REGION을 넣어 준다.
            S3ClientBuilder builder = S3Client.builder();
            if (properties.s3Region() != null && !properties.s3Region().isBlank()) {
                builder.region(Region.of(properties.s3Region().trim()));
            }
            return builder.build();
        }

        @Bean
        ProfileFileStorage s3ProfileFileStorage(S3Client s3Client, StorageProperties properties) {
            return new S3ProfileFileStorage(s3Client, properties.s3Bucket().trim(), properties.prefix());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "jevra.storage.type", havingValue = "local", matchIfMissing = true)
    static class LocalStorageConfig {

        @Bean
        ProfileFileStorage localProfileFileStorage(StorageProperties properties) {
            return new LocalProfileFileStorage(Path.of(properties.localRoot()), properties.prefix());
        }
    }
}
