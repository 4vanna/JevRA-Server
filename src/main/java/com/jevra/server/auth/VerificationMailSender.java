package com.jevra.server.auth;

import java.time.Duration;

/** 인증코드 메일 발송. 테스트에서는 이 인터페이스를 목으로 바꿔 실제 메일을 보내지 않는다. */
public interface VerificationMailSender {

    void send(String email, String code, Duration ttl);
}
