package com.jevra.server.user;

/**
 * users 테이블 한 행.
 *
 * @param passwordHash BCrypt 해시. 예전 Google 가입 계정처럼 비밀번호가 없으면 null.
 * @param employeeId   연결된 구성원 ID(예: V072). 미연결 계정은 null.
 */
public record User(
        Long id,
        String email,
        String passwordHash,
        String name,
        Role role,
        String employeeId
) {
}
