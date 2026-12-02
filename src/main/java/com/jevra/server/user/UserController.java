package com.jevra.server.user;

import com.jevra.server.auth.AuthException;
import com.jevra.server.user.dto.UserResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserRepository userRepository;

    public UserController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /**
     * Access 토큰의 사용자 정보. 앱 시작 시 로그인 상태 확인용, 마이페이지의 소속 팀 표시용.
     * HR이 삭제한 계정은 남은 Access 토큰으로 불러도 401.
     */
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        long userId = Long.parseLong(jwt.getSubject());
        return userRepository.findById(userId)
                .filter(user -> userRepository.isActive(user.id()))
                .map(user -> UserResponse.from(user, userRepository.findCurrentTeam(user.employeeId()).orElse(null)))
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "사용자를 찾을 수 없습니다."));
    }
}
