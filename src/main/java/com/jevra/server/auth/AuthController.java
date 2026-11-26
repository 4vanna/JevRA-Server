package com.jevra.server.auth;

import com.jevra.server.auth.dto.EmailCodeSendRequest;
import com.jevra.server.auth.dto.EmailCodeVerifyRequest;
import com.jevra.server.auth.dto.GoogleLoginRequest;
import com.jevra.server.auth.dto.LoginRequest;
import com.jevra.server.auth.dto.RefreshRequest;
import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.auth.dto.TokenResponse;
import com.jevra.server.user.dto.UserResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")

public class AuthController {

    private final AuthService authService;
    private final EmailVerificationService emailVerificationService;

    public AuthController(AuthService authService, EmailVerificationService emailVerificationService) {
        this.authService = authService;
        this.emailVerificationService = emailVerificationService;
    }

    /** 1단계: 도메인 검사 후 인증코드 메일 발송. */
    @PostMapping("/email/send-code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendCode(@Valid @RequestBody EmailCodeSendRequest request) {
        emailVerificationService.sendCode(request.email());
    }

    /** 2단계: 인증코드 확인. */
    @PostMapping("/email/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verify(@Valid @RequestBody EmailCodeVerifyRequest request) {
        emailVerificationService.verify(request.email(), request.code());
    }

    /** 3단계: 인증된 이메일로 비밀번호를 정하고 가입. 토큰은 로그인할 때 발급한다. */
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    /** Electron 앱이 Google에서 받은 ID 토큰으로 로그인. 처음이면 계정을 만든다. */
    @PostMapping("/google")
    public TokenResponse google(@Valid @RequestBody GoogleLoginRequest request) {
        return authService.loginWithGoogle(request);
    }

    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest request) {
        authService.logout(request.refreshToken());
    }
}
