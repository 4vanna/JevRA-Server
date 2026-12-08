package com.jevra.server.auth.slack;

/** Slack OIDC 인가 코드를 ID 토큰으로 교환하고 서명·표준 클레임을 검증한다. */
public interface SlackOidcClient {

    SlackIdentity exchangeAndVerify(String code, String redirectUri, String expectedNonce);
}
