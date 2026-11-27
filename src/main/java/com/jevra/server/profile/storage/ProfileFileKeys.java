package com.jevra.server.profile.storage;

import java.util.regex.Pattern;

/**
 * 저장 키 생성과 검증. 경로 조작(../ 등)을 막기 위해 ID와 키 형식을 제한한다.
 */
final class ProfileFileKeys {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final String EXTENSION = ".md";

    private ProfileFileKeys() {
    }

    static String build(String prefix, String employeeId, String fileId) {
        requireId("employeeId", employeeId);
        requireId("fileId", fileId);
        return prefix + "/" + employeeId + "/" + fileId + EXTENSION;
    }

    /**
     * 이 저장소가 만든 키인지 확인한다. 다른 prefix나 형식의 키는 거부한다.
     */
    static void requireValid(String prefix, String storageKey) {
        if (storageKey == null) {
            throw new IllegalArgumentException("storageKey가 없습니다.");
        }
        String[] parts = storageKey.split("/", -1);
        boolean valid = parts.length == 3
                && parts[0].equals(prefix)
                && ID.matcher(parts[1]).matches()
                && parts[2].endsWith(EXTENSION)
                && ID.matcher(parts[2].substring(0, parts[2].length() - EXTENSION.length())).matches();
        if (!valid) {
            throw new IllegalArgumentException("잘못된 storageKey입니다: " + storageKey);
        }
    }

    private static void requireId(String name, String value) {
        if (value == null || !ID.matcher(value).matches()) {
            throw new IllegalArgumentException(name + "는 영문·숫자·_·- 1~64자여야 합니다.");
        }
    }
}
