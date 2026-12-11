package com.jevra.server.ai;

import com.jevra.server.ai.dto.AiNormalizeRequest;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

/** 샘플 MD와 함께 배포한 AI-001 응답에 서버가 부여한 파일 ID를 채운다. */
final class ReplayAiNormalizeClient implements AiNormalizeClient {

    private final ObjectMapper objectMapper;

    ReplayAiNormalizeClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public AiNormalizeResult normalize(AiNormalizeRequest request) {
        if (!request.memberId().matches("V[0-9]+") || !request.fileId().matches("[a-zA-Z0-9_-]+")) {
            throw AiNormalizeException.invalidResponse("샘플 파일 또는 구성원 ID 형식이 올바르지 않습니다.", null);
        }
        String path = "sample-data/" + request.memberId();
        try {
            String markdown = new ClassPathResource(path + ".md").getContentAsString(StandardCharsets.UTF_8);
            if (!markdown.equals(request.markdown())) {
                throw AiNormalizeException.invalidResponse("녹화된 응답과 짝이 맞는 샘플 원문이 필요합니다.", null);
            }
            String body = new ClassPathResource(path + ".ai.json").getContentAsString(StandardCharsets.UTF_8)
                    .replace("__FILE_ID__", request.fileId());
            AiNormalizeResponse response = objectMapper.readValue(body, AiNormalizeResponse.class);
            return new AiNormalizeResult(response, HttpAiNormalizeClient.sha256Hex(body.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw AiNormalizeException.invalidResponse("샘플 원문 또는 녹화된 응답을 읽을 수 없습니다: " + path, e);
        }
    }
}
