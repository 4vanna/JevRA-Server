package com.jevra.server.user.admin.dto;

import com.jevra.server.user.Role;
import com.jevra.server.user.dto.NamedRef;
import java.time.Instant;

/**
 * HR 사용자 관리 화면의 사용자 한 명.
 *
 * @param team     HR이 지정한 현재 팀. 구성원 미연결·미배정이면 null
 * @param job      HR이 지정한 대표 직무. 미지정이면 null
 * @param position HR이 지정한 직책. 미지정이면 null
 */
public record AdminUserItem(
        long userId,
        String email,
        String name,
        Role role,
        String employeeId,
        NamedRef team,
        NamedRef job,
        String position,
        Instant createdAt
) {
}
