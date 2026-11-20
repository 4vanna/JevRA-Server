package com.jevra.server.user;

/**
 * users 테이블 한 행.
 *
 * @param passwordHash 이메일 가입 사용자의 BCrypt 해시.
 */
public record User(
        Long id,
        String email,
        String passwordHash,
        String name,
        Role role
) {
}
