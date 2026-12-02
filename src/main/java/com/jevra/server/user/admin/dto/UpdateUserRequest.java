package com.jevra.server.user.admin.dto;

import com.jevra.server.user.Role;
import jakarta.validation.constraints.Size;

/**
 * HR의 사용자 부분 수정. 보내지 않은(null) 칸은 바꾸지 않는다.
 * {@code teamId}·{@code jobId}·{@code position}에 빈 문자열을 보내면 지정을 해제한다.
 *
 * @param role     역할
 * @param teamId   현재 팀 (예: T001). 바꾸면 소속 이력이 남는다
 * @param jobId    대표 직무 (예: J05)
 * @param position 직책
 */
public record UpdateUserRequest(
        Role role,
        String teamId,
        String jobId,
        @Size(max = 50) String position
) {
    public boolean touchesEmployee() {
        return teamId != null || jobId != null || position != null;
    }
}
