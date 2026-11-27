package com.jevra.server.ai.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.profile.ProfileFileStatus;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AiNormalizeDtoTests {

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    Validator validator;

    @Test
    void AI_001_정규화_요청_DTO가_camelCase로_직렬화되고_검증을_통과한다() throws Exception {
        AiNormalizeRequest request = new AiNormalizeRequest("file-v072-001", "V072", "# 구성원 V072\n...");

        assertThat(validator.validate(request)).isEmpty();
        String json = objectMapper.writeValueAsString(request);
        assertThat(json)
                .contains("\"fileId\":\"file-v072-001\"")
                .contains("\"memberId\":\"V072\"")
                .contains("\"markdown\":\"# 구성원 V072\\n...\"");

        AiNormalizeRequest blankMarkdown = new AiNormalizeRequest("file-v072-001", "V072", "   ");
        assertThat(validator.validate(blankMarkdown))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("markdown");
    }

    @Test
    void AI_001_camelCase_성공_응답_fixture가_올바르게_역직렬화된다() throws Exception {
        AiNormalizeResponse response = readFixture("fixtures/ai/normalize-response-v072.json", AiNormalizeResponse.class);

        assertThat(validator.validate(response)).isEmpty();
        assertThat(response.fileId()).isEqualTo("file-v072-001");
        assertThat(response.memberId()).isEqualTo("V072");
        assertThat(response.standardVersion()).isEqualTo("2026-11-26.1");

        // HR 검토 필요 판별 및 BE 파일 상태 도출
        assertThat(response.requiresHrReview()).isTrue();
        assertThat(response.resolveFileStatus()).isEqualTo(ProfileFileStatus.REVIEW_REQUIRED);

        // normalized 요약 및 mention 목록
        AiNormalizedPayload normalized = response.normalized();
        assertThat(normalized).isNotNull();
        assertThat(normalized.countOf(AiMentionStatus.AUTO)).isEqualTo(3);
        assertThat(normalized.countOf(AiMentionStatus.HR)).isEqualTo(3);
        assertThat(normalized.countOf(AiMentionStatus.EXCLUDED)).isEqualTo(1);
        assertThat(normalized.mentions()).hasSize(7);

        // 1) AUTO / by=jev
        AiNormalizedMention clientAuto = normalized.mentions().get(0);
        assertThat(clientAuto.mentionId()).isEqualTo("V072:76:client:0");
        assertThat(clientAuto.rowId()).isEqualTo("V072:76");
        assertThat(clientAuto.type()).isEqualTo(AiEntityType.CLIENT);
        assertThat(clientAuto.sourceField()).isEqualTo("client");
        assertThat(clientAuto.raw()).isEqualTo("철도공");
        assertThat(clientAuto.status()).isEqualTo(AiMentionStatus.AUTO);
        assertThat(clientAuto.standardId()).isEqualTo("C18");
        assertThat(clientAuto.standardName()).isEqualTo("한국철도공사");
        assertThat(clientAuto.hrReason()).isNull();
        assertThat(clientAuto.suggestions()).isEmpty();
        assertThat(clientAuto.confidence()).isEqualTo(0.99);
        assertThat(clientAuto.by()).isEqualTo(AiDecisionBy.JEV);

        // 2) AUTO / by=alias
        AiNormalizedMention aliasAuto = normalized.mentions().get(1);
        assertThat(aliasAuto.by()).isEqualTo(AiDecisionBy.ALIAS);
        assertThat(aliasAuto.standardId()).isEqualTo("S070");
        assertThat(aliasAuto.standardName()).isEqualTo("Spring Framework");

        // 3) AUTO / by=jev-retry (하이픈 wire 값)
        AiNormalizedMention retryAuto = normalized.mentions().get(2);
        assertThat(retryAuto.mentionId()).isEqualTo("V072:76:skills:4");
        assertThat(retryAuto.by()).isEqualTo(AiDecisionBy.JEV_RETRY);
        assertThat(retryAuto.standardId()).isEqualTo("S443");
        assertThat(retryAuto.standardName()).isEqualTo("Apache Kafka");
        assertThat(retryAuto.confidence()).isEqualTo(0.91);

        // 4) HR / LOW_CONFIDENCE + suggestions 1건
        AiNormalizedMention projectHr = normalized.mentions().get(3);
        assertThat(projectHr.type()).isEqualTo(AiEntityType.PROJECT);
        assertThat(projectHr.status()).isEqualTo(AiMentionStatus.HR);
        assertThat(projectHr.standardId()).isNull();
        assertThat(projectHr.hrReason()).isEqualTo(AiHrReason.LOW_CONFIDENCE);
        assertThat(projectHr.suggestions()).containsExactly(
                new AiMentionSuggestion("P2357", "한국철도공사 2024년 실적 정산 데이터 전환 2차 구축", 0.55)
        );

        // 5) HR / NEW
        AiNormalizedMention clientNew = normalized.mentions().get(4);
        assertThat(clientNew.hrReason()).isEqualTo(AiHrReason.NEW);
        assertThat(clientNew.suggestions()).isEmpty();

        // 6) HR / UNDECIDABLE + suggestions 2건
        AiNormalizedMention roleUndecidable = normalized.mentions().get(5);
        assertThat(roleUndecidable.type()).isEqualTo(AiEntityType.ROLE);
        assertThat(roleUndecidable.hrReason()).isEqualTo(AiHrReason.UNDECIDABLE);
        assertThat(roleUndecidable.suggestions()).containsExactly(
                new AiMentionSuggestion("R01", "PM", 0.48),
                new AiMentionSuggestion("R02", "PL", 0.44)
        );

        // 7) EXCLUDED
        AiNormalizedMention excluded = normalized.mentions().get(6);
        assertThat(excluded.status()).isEqualTo(AiMentionStatus.EXCLUDED);
        assertThat(excluded.raw()).isEqualTo("사업지원");
        assertThat(excluded.standardId()).isNull();
        assertThat(excluded.hrReason()).isNull();

        // preprocessed 유연 JsonNode 보존 검증 (sourceRows 및 HR 확정용 mentions)
        JsonNode preprocessed = response.preprocessed();
        assertThat(preprocessed).isNotNull();
        assertThat(preprocessed.path("fileId").asString()).isEqualTo("file-v072-001");
        assertThat(preprocessed.path("sourceRows").get(0).path("cells").path("고객사").asString())
                .isEqualTo("철도공");
        assertThat(preprocessed.path("mentions").get(0).path("mentionId").asString())
                .isEqualTo("V072:76:client:0");
    }

    @Test
    void standardVersion이_비어있거나_생략된_응답과_HR_미검토_0건_응답이_정상_처리된다() throws Exception {
        String jsonWithoutStandardVersion = """
                {
                  "fileId": "file-v072-002",
                  "memberId": "V072",
                  "preprocessed": null,
                  "normalized": {
                    "summary": { "AUTO": 1 },
                    "mentions": [
                      {
                        "mentionId": "V072:76:client:0",
                        "rowId": "V072:76",
                        "type": "CLIENT",
                        "sourceField": "client",
                        "fragmentIndex": 0,
                        "raw": "한국철도공사",
                        "status": "AUTO",
                        "standardId": "C18",
                        "standardName": "한국철도공사",
                        "hrReason": null,
                        "suggestions": [],
                        "confidence": 1.0,
                        "by": "rule",
                        "modelVersion": null,
                        "reason": "표준명 완전 일치"
                      }
                    ]
                  }
                }
                """;

        AiNormalizeResponse response = objectMapper.readValue(jsonWithoutStandardVersion, AiNormalizeResponse.class);

        assertThat(validator.validate(response)).isEmpty();
        assertThat(response.standardVersion()).isNull();
        assertThat(response.preprocessed()).isNull();
        assertThat(response.requiresHrReview()).isFalse();
        assertThat(response.resolveFileStatus()).isEqualTo(ProfileFileStatus.COMPLETED);
        assertThat(response.normalized().countOf(AiMentionStatus.HR)).isZero();
        assertThat(response.normalized().countOf(AiMentionStatus.EXCLUDED)).isZero();
    }

    @Test
    void V069_실제_정규화_131건과_11종_엔티티_묶음정책이_camelCase로_오류없이_역직렬화된다() throws Exception {
        AiNormalizeResponse response = readFixture("fixtures/ai/normalize-response-v069.json", AiNormalizeResponse.class);

        assertThat(validator.validate(response)).isEmpty();
        assertThat(response.fileId()).isEqualTo("V069");
        assertThat(response.memberId()).isEqualTo("V069");

        AiNormalizedPayload payload = response.normalized();
        assertThat(payload.countOf(AiMentionStatus.AUTO)).isEqualTo(125);
        assertThat(payload.countOf(AiMentionStatus.HR)).isEqualTo(6);
        assertThat(payload.hasPendingHrReview()).isTrue();
        assertThat(payload.mentions()).hasSize(131);

        // 11종 엔티티 유형이 모두 빠짐없이 파싱됨
        assertThat(payload.mentions().stream().map(AiNormalizedMention::type).distinct().toList())
                .containsExactlyInAnyOrder(AiEntityType.values());

        // CERT_NAME → DB CERTIFICATION 매핑 & 팀·프로젝트·고객사 비클러스터링 정책 확인
        assertThat(AiEntityType.CERT_NAME.dbEntityType()).isEqualTo("CERTIFICATION");
        assertThat(AiEntityType.TEAM.isClusterable()).isFalse();
        assertThat(AiEntityType.PROJECT.isClusterable()).isFalse();
        assertThat(AiEntityType.CLIENT.isClusterable()).isFalse();
        assertThat(AiEntityType.ROLE.isClusterable()).isTrue();
        assertThat(AiEntityType.SKILL.isClusterable()).isTrue();
        assertThat(AiEntityType.MEMBER_SKILL.isClusterable()).isTrue();
        assertThat(AiEntityType.CERT_NAME.isClusterable()).isTrue();

        // mention 단위 fragmentIndex 및 modelVersion 확인 (rule=null, jev="jev-1.13.0")
        AiNormalizedMention ruleMention = payload.mentions().stream()
                .filter(m -> m.mentionId().equals("V069:58:role:0"))
                .findFirst().orElseThrow();
        assertThat(ruleMention.fragmentIndex()).isZero();
        assertThat(ruleMention.by()).isEqualTo(AiDecisionBy.RULE);
        assertThat(ruleMention.modelVersion()).isNull();

        AiNormalizedMention jevMention = payload.mentions().stream()
                .filter(m -> m.mentionId().equals("V069:73:client:0"))
                .findFirst().orElseThrow();
        assertThat(jevMention.status()).isEqualTo(AiMentionStatus.HR);
        assertThat(jevMention.hrReason()).isEqualTo(AiHrReason.NEW);
        assertThat(jevMention.modelVersion()).isEqualTo("jev-1.13.0");
        assertThat(jevMention.suggestions()).containsExactly(
                new AiMentionSuggestion("C73", "농심", 0.44)
        );
    }

    @Test
    void AI_오류_응답_400_422_500이_올바르게_역직렬화되고_재시도_가능여부가_판별된다() throws Exception {
        // 422 PARSE_FAILED (재시도 불가)
        AiErrorResponse parseError = readFixture("fixtures/ai/normalize-error-parse.json", AiErrorResponse.class);
        assertThat(validator.validate(parseError)).isEmpty();
        assertThat(parseError.error().code()).isEqualTo("PARSE_FAILED");
        assertThat(parseError.error().stage()).isEqualTo(AiProcessingStage.PARSE);
        assertThat(parseError.error().isRetryable()).isFalse();

        // 500 STAGE_FAILED / judge (재시도 가능)
        AiErrorResponse stageError = readFixture("fixtures/ai/normalize-error-stage.json", AiErrorResponse.class);
        assertThat(validator.validate(stageError)).isEmpty();
        assertThat(stageError.error().code()).isEqualTo("STAGE_FAILED");
        assertThat(stageError.error().stage()).isEqualTo(AiProcessingStage.JUDGE);
        assertThat(stageError.error().isRetryable()).isTrue();

        // 400 INVALID_INPUT / stage 없음 (재시도 불가)
        AiErrorResponse invalidInput = readFixture("fixtures/ai/normalize-error-invalid-input.json", AiErrorResponse.class);
        assertThat(validator.validate(invalidInput)).isEmpty();
        assertThat(invalidInput.error().code()).isEqualTo("INVALID_INPUT");
        assertThat(invalidInput.error().stage()).isNull();
        assertThat(invalidInput.error().isRetryable()).isFalse();

        // JevRA-AI 파이프라인 단계 소문자/대문자 역직렬화 확인
        assertThat(objectMapper.readValue("\"parse\"", AiProcessingStage.class)).isEqualTo(AiProcessingStage.PARSE);
        assertThat(objectMapper.readValue("\"judge\"", AiProcessingStage.class)).isEqualTo(AiProcessingStage.JUDGE);
        assertThat(objectMapper.readValue("\"retry\"", AiProcessingStage.class)).isEqualTo(AiProcessingStage.RETRY);
        assertThat(objectMapper.readValue("\"output\"", AiProcessingStage.class)).isEqualTo(AiProcessingStage.OUTPUT);
    }

    @Test
    void 직렬화_역직렬화_왕복시_camelCase_키와_jev_retry가_유지된다() throws Exception {
        AiNormalizeResponse original = readFixture("fixtures/ai/normalize-response-v072.json", AiNormalizeResponse.class);

        String serialized = objectMapper.writeValueAsString(original);
        assertThat(serialized)
                .contains("\"by\":\"jev-retry\"")
                .contains("\"mentionId\":\"V072:76:skills:4\"")
                .contains("\"standardId\":\"S443\"")
                .doesNotContain("\"mention_id\"")
                .doesNotContain("\"standard_id\"")
                .doesNotContain("requiresHrReview");

        AiNormalizeResponse roundTripped = objectMapper.readValue(serialized, AiNormalizeResponse.class);
        assertThat(roundTripped.normalized().mentions().get(2).by()).isEqualTo(AiDecisionBy.JEV_RETRY);
        assertThat(validator.validate(roundTripped)).isEmpty();
    }

    @Test
    void 필수값_누락이나_판정_규칙_위반시_검증에_실패한다() {
        // normalized가 null인 응답
        AiNormalizeResponse missingNormalized = new AiNormalizeResponse("file-1", "V001", null, null, null);
        Set<ConstraintViolation<AiNormalizeResponse>> responseViolations = validator.validate(missingNormalized);
        assertThat(responseViolations)
                .extracting(v -> v.getPropertyPath().toString())
                .contains("normalized");

        // AUTO인데 standardId 누락 + confidence 범위 초과(>1.0)
        AiNormalizedMention invalidAuto = new AiNormalizedMention(
                "V001:1:skill:0", "V001:1", AiEntityType.SKILL, "skills", 0, "Java",
                AiMentionStatus.AUTO, null, null, null, List.of(), 1.5, AiDecisionBy.JEV, "jev-1.13.0", "invalid"
        );
        assertThat(validator.validate(invalidAuto))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("confidence", "autoStandardPresent");

        // HR인데 hrReason 누락
        AiNormalizedMention invalidHr = new AiNormalizedMention(
                "V001:1:skill:0", "V001:1", AiEntityType.SKILL, "skills", 0, "Java",
                AiMentionStatus.HR, null, null, null, List.of(), 0.4, AiDecisionBy.JEV, "jev-1.13.0", "missing reason"
        );
        assertThat(validator.validate(invalidHr))
                .extracting(v -> v.getPropertyPath().toString())
                .contains("hrReasonPresent");

        // 알 수 없는 by 값은 역직렬화 시 거부된다
        assertThatThrownBy(() -> AiDecisionBy.fromValue("unknown-actor"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private <T> T readFixture(String classpathLocation, Class<T> type) throws IOException {
        try (InputStream is = new ClassPathResource(classpathLocation).getInputStream()) {
            return objectMapper.readValue(is, type);
        }
    }
}
