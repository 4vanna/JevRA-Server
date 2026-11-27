package com.jevra.server.profile.storage;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * S3 저장소. 자격증명은 SDK 기본 체인을 쓴다(배포 환경은 ServiceAccount s3-access의 IRSA).
 * 버킷 기본 암호화(SSE-S3)가 적용되므로 요청에 암호화 옵션을 따로 넣지 않는다.
 */
public class S3ProfileFileStorage implements ProfileFileStorage {

    private static final String CONTENT_TYPE = "text/markdown; charset=UTF-8";

    private final S3Client s3;
    private final String bucket;
    private final String prefix;

    public S3ProfileFileStorage(S3Client s3, String bucket, String prefix) {
        this.s3 = s3;
        this.bucket = bucket;
        this.prefix = prefix;
    }

    @Override
    public String save(String employeeId, String fileId, byte[] content) {
        String key = ProfileFileKeys.build(prefix, employeeId, fileId);
        s3.putObject(request -> request.bucket(bucket).key(key).contentType(CONTENT_TYPE),
                RequestBody.fromBytes(content));
        return key;
    }

    @Override
    public byte[] load(String storageKey) {
        ProfileFileKeys.requireValid(prefix, storageKey);
        try {
            return s3.getObjectAsBytes(request -> request.bucket(bucket).key(storageKey)).asByteArray();
        } catch (NoSuchKeyException e) {
            throw new ProfileFileNotFoundException(storageKey);
        }
    }

    @Override
    public void delete(String storageKey) {
        ProfileFileKeys.requireValid(prefix, storageKey);
        s3.deleteObject(request -> request.bucket(bucket).key(storageKey));
    }
}
