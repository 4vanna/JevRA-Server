package com.jevra.server.auth;

import com.jevra.server.auth.dto.LoginRequest;
import com.jevra.server.auth.dto.RefreshRequest;
import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.auth.dto.SlackConfigResponse;
import com.jevra.server.auth.dto.SlackLoginRequest;
import com.jevra.server.auth.dto.TokenResponse;
import com.jevra.server.user.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "01. 인증", description = "회원가입, 로그인, Slack OIDC 로그인, 토큰 재발급·로그아웃 API (토큰 불필요)")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 허용 도메인(sk.com) 이메일과 비밀번호로 바로 가입. 토큰은 로그인할 때 발급한다. */
    @Operation(
            summary = "회원가입",
            description = "[공개] 허용 도메인(sk.com) 이메일과 비밀번호로 신규 계정을 생성합니다. employeeId를 생략하면 미사용 사번(V201~)을 자동 발급하고 employee 기본 행을 함께 연결합니다. 토큰은 로그인 시 발급됩니다."
    )
    @SecurityRequirements
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }

    @Operation(
            summary = "로그인 (토큰 발급)",
            description = "[공개] 이메일·비밀번호 검증 후 Access/Refresh 토큰을 발급합니다. 응답의 accessToken을 우측 상단 Authorize에 입력해 인증 API를 호출할 수 있습니다."
    )
    @SecurityRequirements
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @Operation(
            summary = "Slack OIDC 설정 조회",
            description = "[공개] 프론트엔드 Slack 로그인 버튼 구성에 필요한 활성화 여부, Client ID, 허용 워크스페이스 ID를 반환합니다."
    )
    @SecurityRequirements
    @GetMapping("/slack/config")
    public SlackConfigResponse slackConfig() {
        return authService.slackConfig();
    }

    @Operation(
            summary = "Slack OIDC 로그인 (토큰 발급)",
            description = "[공개] Slack OIDC 인가 코드를 검증하고, HR이 사전에 등록한 활성 계정과 연동한 뒤 기존과 동일한 Access/Refresh 토큰을 발급합니다. 로그인을 시작할 때 만든 nonce가 필수이며, 없으면 400, ID 토큰의 nonce와 다르면 401입니다."
    )
    @SecurityRequirements
    @PostMapping("/slack")
    public TokenResponse loginWithSlack(@Valid @RequestBody SlackLoginRequest request) {
        return authService.loginWithSlack(request);
    }

    @Operation(
            summary = "토큰 재발급",
            description = "[공개] 유효한 Refresh 토큰으로 새 Access/Refresh 토큰 쌍을 재발급합니다(기존 Refresh 토큰 회전 폐기)."
    )
    @SecurityRequirements
    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request.refreshToken());
    }

    @Operation(
            summary = "로그아웃",
            description = "[공개] 전달된 Refresh 토큰을 폐기합니다."
    )
    @SecurityRequirements
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest request) {
        authService.logout(request.refreshToken());
    }
}
