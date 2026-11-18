package com.jevra.server.user;

/** 클라이언트에 내려주는 사용자 정보. 비밀번호 해시 등은 포함하지 않는다. */
public record UserResponse(Long id, String email, String name, Role role) {

    public static UserResponse from(User user) {
        return new UserResponse(user.id(), user.email(), user.name(), user.role());
    }
}
