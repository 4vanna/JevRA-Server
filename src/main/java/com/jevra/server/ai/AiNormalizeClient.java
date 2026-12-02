package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiNormalizeRequest;

/**
 * AI 경력 정규화 클라이언트 인터페이스 ({@code POST /api/v1/normalize}, AI-001).
 *
 * <p>설정({@code jevra.ai.normalize.mode})에 따라 실서버 HTTP 구현체({@link HttpAiNormalizeClient})
 * 또는 Mock fixture 구현체({@link MockAiNormalizeClient})가 주입된다.
 */
public interface AiNormalizeClient {

    /**
     * 경력 Markdown 원문을 AI 서버에 전달하고 정규화 결과를 반환한다.
     *
     * @throws AiNormalizeException 타임아웃, 연결 실패, AI HTTP 오류(400/422/5xx), 잘못된 응답 형식 시
     */
    AiNormalizeResult normalize(AiNormalizeRequest request);
}
