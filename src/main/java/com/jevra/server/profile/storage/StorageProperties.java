package com.jevra.server.profile.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * jevra.storage.* 설정.
 *
 * @param type      저장소 종류. {@code s3} 또는 {@code local}(기본값).
 * @param prefix    저장 키 앞부분. 포털에서 정한 {@code jevra-profile-files}.
 * @param s3Bucket  S3 버킷. 배포 환경은 ConfigMap s3-config의 S3_BUCKET.
 * @param s3Region  S3 리전. 비우면 SDK 기본 체인(AWS_REGION 등)을 쓴다.
 * @param localRoot local 저장소의 루트 폴더.
 */
@ConfigurationProperties(prefix = "jevra.storage")
public record StorageProperties(
        String type,
        String prefix,
        String s3Bucket,
        String s3Region,
        String localRoot
) {

    public static final String DEFAULT_PREFIX = "jevra-profile-files";

    public StorageProperties {
        type = isBlank(type) ? "local" : type.trim().toLowerCase();
        prefix = isBlank(prefix) ? DEFAULT_PREFIX : prefix.trim();
        if (!prefix.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("jevra.storage.prefix는 영문·숫자·_·-만 쓸 수 있습니다.");
        }
        if (type.equals("s3") && isBlank(s3Bucket)) {
            throw new IllegalStateException("jevra.storage.type=s3이면 S3_BUCKET이 필요합니다.");
        }
        if (isBlank(localRoot)) {
            localRoot = "data/profile-files";
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
