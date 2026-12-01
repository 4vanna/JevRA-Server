package com.jevra.server.user;

/**
 * JevRA 사용자 역할.
 * 역할을 추가하면 Access 토큰 role 클레임과 ROLE_{역할} 권한에 자동으로 반영된다.
 * 역할별 API 제한은 각 API에 @PreAuthorize("hasRole('...')")로 선언한다.
 */
public enum Role {
    PM,
    HR,
    TEAM_LEAD,
    EMPLOYEE
}
