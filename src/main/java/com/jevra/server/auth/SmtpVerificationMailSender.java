package com.jevra.server.auth;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** spring.mail.* 설정의 SMTP 서버로 인증코드를 보낸다. */
@Component
public class SmtpVerificationMailSender implements VerificationMailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpVerificationMailSender.class);

    private final JavaMailSender mailSender;
    private final String from;

    public SmtpVerificationMailSender(JavaMailSender mailSender,
                                      @Value("${jevra.mail.from:${spring.mail.username:}}") String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @Override
    public void send(String email, String code, Duration ttl) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (!from.isBlank()) {
            message.setFrom(from);
        }
        message.setTo(email);
        message.setSubject("[JevRA] 이메일 인증코드");
        message.setText("""
                JevRA 회원가입 인증코드입니다.

                인증코드: %s

                %d분 안에 입력해 주세요.
                본인이 요청하지 않았다면 이 메일은 무시하셔도 됩니다.
                """.formatted(code, Math.max(1, ttl.toMinutes())));

        try {
            mailSender.send(message);
        } catch (MailException e) {
            log.warn("인증 메일 발송 실패: {}", e.getMessage());
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE, "인증 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }
}
