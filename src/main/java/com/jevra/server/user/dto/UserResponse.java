package com.jevra.server.user.dto;

import com.jevra.server.user.Role;
import com.jevra.server.user.User;

/**
 * 클라이언트에 내려주는 사용자 정보. 비밀번호 해시 등은 포함하지 않는다.
 *
 * @param team HR이 지정한 현재 팀 ({@code employee.current_team_id}). 구성원 미연결·팀 미배정이면 null.
 */
public record UserResponse(Long id, String email, String name, Role role, String employeeId, NamedRef team) {

    public static UserResponse from(User user) {
        return from(user, null);
    }

    public static UserResponse from(User user, NamedRef team) {
        return new UserResponse(user.id(), user.email(), user.name(), user.role(), user.employeeId(), team);
    }
}
