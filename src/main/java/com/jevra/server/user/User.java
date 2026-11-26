package com.jevra.server.user;

/**
 * users 테이블 한 행.
 *
 * @param passwordHash 이메일 가입 사용자의 BCrypt 해시. Google로만 가입한 사용자는 null.
 * @param googleId     Google 계정 고유 ID(sub). Google을 연결하지 않은 사용자는 null.
 */
public record User(
        Long id,
        String email,
        String passwordHash,
        String name,
        Role role,
        String googleId
) {
}
