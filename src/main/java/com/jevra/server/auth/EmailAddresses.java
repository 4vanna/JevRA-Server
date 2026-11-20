package com.jevra.server.auth;

import java.util.Locale;

/** 이메일 주소 공통 처리. 대소문자·공백 차이로 다른 계정이 생기지 않게 한 곳에서 정규화한다. */
public final class EmailAddresses {

    private EmailAddresses() {
    }

    public static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /** 정규화된 이메일의 @ 뒤 도메인. */
    public static String domainOf(String normalizedEmail) {
        return normalizedEmail.substring(normalizedEmail.lastIndexOf('@') + 1);
    }
}
