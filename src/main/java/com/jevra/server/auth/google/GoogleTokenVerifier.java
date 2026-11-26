package com.jevra.server.auth.google;

/**
 * Electron 앱이 Google에서 받은 ID 토큰을 검증한다.
 * 테스트에서는 이 인터페이스를 목(mock)으로 바꿔 Google 서버 없이 검증한다.
 */
public interface GoogleTokenVerifier {

    /**
     * @throws com.jevra.server.auth.AuthException 토큰이 유효하지 않거나 Google 로그인이 설정되지 않은 경우
     */
    GoogleUser verify(String idToken);
}
