package com.jevra.server.user;

/**
 * users 테이블 한 행.
 *
 * @param passwordHash BCrypt 해시. Slack 사전 등록·예전 Google 가입 계정처럼 비밀번호가 없으면 null.
 * @param employeeId   연결된 구성원 ID(예: V072). 미연결 계정은 null.
 * @param slackTeamId  연동된 Slack 워크스페이스 ID. 미연동이면 null.
 * @param slackUserId  연동된 Slack 사용자 ID. 미연동이면 null.
 */
public record User(
        Long id,
        String email,
        String passwordHash,
        String name,
        Role role,
        String employeeId,
        String slackTeamId,
        String slackUserId
) {
    public User(Long id, String email, String passwordHash, String name, Role role, String employeeId) {
        this(id, email, passwordHash, name, role, employeeId, null, null);
    }
}
