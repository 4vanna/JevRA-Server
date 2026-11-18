package com.jevra.server.auth.google;

/** 검증이 끝난 Google ID 토큰에서 꺼낸 사용자 정보. */
public record GoogleUser(String googleId, String email, String name) {
}
