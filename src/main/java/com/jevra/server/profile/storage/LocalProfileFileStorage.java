package com.jevra.server.profile.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * 파일 시스템 저장소. 로컬 개발과 테스트에서 S3 없이 쓴다. 저장 키를 루트 아래 상대 경로로 쓴다.
 */
public class LocalProfileFileStorage implements ProfileFileStorage {

    private final Path root;
    private final String prefix;

    public LocalProfileFileStorage(Path root, String prefix) {
        this.root = root.toAbsolutePath().normalize();
        this.prefix = prefix;
    }

    @Override
    public String save(String employeeId, String fileId, byte[] content) {
        String key = ProfileFileKeys.build(prefix, employeeId, fileId);
        Path path = resolve(key);
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, content);
        } catch (IOException e) {
            throw new UncheckedIOException("파일을 저장하지 못했습니다: " + key, e);
        }
        return key;
    }

    @Override
    public byte[] load(String storageKey) {
        ProfileFileKeys.requireValid(prefix, storageKey);
        try {
            return Files.readAllBytes(resolve(storageKey));
        } catch (NoSuchFileException e) {
            throw new ProfileFileNotFoundException(storageKey);
        } catch (IOException e) {
            throw new UncheckedIOException("파일을 읽지 못했습니다: " + storageKey, e);
        }
    }

    @Override
    public void delete(String storageKey) {
        ProfileFileKeys.requireValid(prefix, storageKey);
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (IOException e) {
            throw new UncheckedIOException("파일을 지우지 못했습니다: " + storageKey, e);
        }
    }

    private Path resolve(String storageKey) {
        Path path = root.resolve(storageKey).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("잘못된 storageKey입니다: " + storageKey);
        }
        return path;
    }
}
