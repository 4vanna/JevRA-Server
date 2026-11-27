package com.jevra.server.profile.storage;

public class ProfileFileNotFoundException extends RuntimeException {

    public ProfileFileNotFoundException(String storageKey) {
        super("저장된 파일이 없습니다: " + storageKey);
    }
}
