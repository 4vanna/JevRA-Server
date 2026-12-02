package com.jevra.server.profile;

import com.jevra.server.ai.dto.AiEntityType;
import com.jevra.server.ai.dto.AiMentionSuggestion;
import com.jevra.server.ai.dto.AiNormalizeResponse;
import com.jevra.server.ai.dto.AiNormalizedMention;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.standard.LookupKeys;
import com.jevra.server.standard.StandardEntityType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * AI 정규화 성공 결과를 {@code source_row} · {@code review_cluster} · {@code decision_log}에
 * 단일 트랜잭션으로 영속화하는 {@link ProfileNormalizationResultHandler} 구현체 (#64, JEV-134).
 *
 * <p>{@link ProfileNormalizationService}의 성공 상태 전이 트랜잭션 안에서 실행되므로,
 * 결과 저장 중 예외가 발생하면 작업·파일 상태 전이까지 함께 롤백된다.
 */
@Component
public class ProfileNormalizationResultPersister implements ProfileNormalizationResultHandler {

    private static final int FALLBACK_LINE_START = 900_000;

    private final ProfileNormalizationResultRepository repository;
    private final ObjectMapper objectMapper;

    public ProfileNormalizationResultPersister(
            ProfileNormalizationResultRepository repository,
            ObjectMapper objectMapper
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onNormalized(String fileId, String jobId, String employeeId, AiNormalizeResponse response) {
        JsonNode preprocessed = response.preprocessed();
        Map<String, JsonNode> preprocessedMentionsById = indexPreprocessedMentions(preprocessed);

        // 재정규화 시 이전 최신 판정 체인 연결 및 기존 묶음 카운트 재집계 대상 확보
        List<ProfileNormalizationResultRepository.PriorDecisionLink> priorLinks =
                repository.findLatestDecisionLinksByFile(fileId);
        Map<DecisionFragmentKey, String> priorDecisionByKey = new HashMap<>();
        Set<String> touchedClusterIds = new LinkedHashSet<>();
        for (ProfileNormalizationResultRepository.PriorDecisionLink link : priorLinks) {
            priorDecisionByKey.put(
                    new DecisionFragmentKey(link.sourceRowId(), link.sourceField(), link.fragmentIndexKey()),
                    link.decisionId()
            );
            if (link.reviewClusterId() != null) {
                touchedClusterIds.add(link.reviewClusterId());
            }
        }
        if (!priorLinks.isEmpty()) {
            repository.deactivateLatestDecisionsByFile(fileId);
        }

        // 1) preprocessed.sourceRows(또는 source_rows) -> source_row upsert
        Map<String, String> sourceRowIdByRawRowId = new HashMap<>();
        Map<Integer, String> sourceRowIdByLine = new HashMap<>();
        Map<String, JsonNode> sourceRowCellsByRowId = new HashMap<>();
        persistPreprocessedSourceRows(
                fileId,
                employeeId,
                preprocessed,
                sourceRowIdByRawRowId,
                sourceRowIdByLine,
                sourceRowCellsByRowId
        );

        List<AiNormalizedMention> mentions = (response.normalized() == null || response.normalized().mentions() == null)
                ? List.of()
                : response.normalized().mentions();

        // 2) 각 mention의 source_row 해석(누락된 행은 fallback 생성) 및 묶음 검토 대상 수집
        int fallbackLineCursor = FALLBACK_LINE_START;
        List<PreparedDecision> prepared = new ArrayList<>(mentions.size());
        Map<ClusterTargetKey, String> clusterRepresentatives = new TreeMap<>();

        for (AiNormalizedMention mention : mentions) {
            ResolvedSourceRow resolvedRow = resolveOrCreateSourceRow(
                    fileId,
                    employeeId,
                    mention,
                    sourceRowIdByRawRowId,
                    sourceRowIdByLine,
                    fallbackLineCursor
            );
            fallbackLineCursor = resolvedRow.nextFallbackLine();

            StandardEntityType dbEntityType = StandardEntityType.valueOf(mention.type().dbEntityType());
            DecisionStatus decisionStatus = DecisionStatus.fromAiStatus(mention.status());
            DecisionMethod decisionMethod = DecisionMethod.fromAiDecisionBy(mention.by());
            JsonNode mentionPayloadNode = preprocessedMentionsById.get(mention.mentionId());

            ClusterTargetKey clusterTarget = null;
            if (decisionStatus == DecisionStatus.REVIEW_REQUIRED && mention.type().isClusterable()) {
                JsonNode sourceRowCells = sourceRowCellsByRowId.get(resolvedRow.sourceRowId());
                String clusterKey = resolveClusterKey(mention, mentionPayloadNode, sourceRowCells);
                clusterTarget = new ClusterTargetKey(dbEntityType, clusterKey);
                clusterRepresentatives.putIfAbsent(clusterTarget, representativeText(mention));
            }

            prepared.add(new PreparedDecision(
                    mention,
                    resolvedRow.sourceRowId(),
                    dbEntityType,
                    decisionStatus,
                    decisionMethod,
                    mentionPayloadNode,
                    clusterTarget
            ));
        }

        // 3) review_cluster upsert (결정적 정렬 순서로 교착 방지)
        Map<ClusterTargetKey, String> clusterIdByTarget = new HashMap<>();
        for (Map.Entry<ClusterTargetKey, String> entry : clusterRepresentatives.entrySet()) {
            ClusterTargetKey target = entry.getKey();
            String clusterId = repository.upsertReviewCluster(
                    newId("rc"),
                    target.entityType(),
                    target.clusterKey(),
                    entry.getValue()
            );
            clusterIdByTarget.put(target, clusterId);
            touchedClusterIds.add(clusterId);
        }

        // 4) decision_log append-only 삽입
        Map<DecisionFragmentKey, String> insertedInBatch = new HashMap<>();
        for (PreparedDecision item : prepared) {
            AiNormalizedMention mention = item.mention();
            int fragmentKey = mention.fragmentIndex() == null ? -1 : mention.fragmentIndex();
            DecisionFragmentKey key = new DecisionFragmentKey(item.sourceRowId(), mention.sourceField(), fragmentKey);

            String previousDecisionId = insertedInBatch.get(key);
            if (previousDecisionId != null) {
                repository.deactivateDecision(previousDecisionId);
            } else {
                previousDecisionId = priorDecisionByKey.get(key);
            }

            String decisionId = newId("dec");
            String reviewClusterId = item.clusterTarget() == null
                    ? null
                    : clusterIdByTarget.get(item.clusterTarget());

            repository.insertDecisionLog(new ProfileNormalizationResultRepository.DecisionInsertParams(
                    decisionId,
                    jobId,
                    item.sourceRowId(),
                    reviewClusterId,
                    mention.mentionId(),
                    mention.sourceField(),
                    mention.fragmentIndex(),
                    mention.raw(),
                    item.entityType(),
                    blankToNull(mention.standardId()),
                    item.status(),
                    mention.hrReason() == null ? null : mention.hrReason().name(),
                    item.method(),
                    scaleConfidence(mention.confidence()),
                    resolveInitialModelDecision(mention),
                    blankToNull(mention.modelVersion()),
                    serializeCandidates(mention.suggestions()),
                    serializeMentionPayload(item.mentionPayloadNode()),
                    extractText(item.mentionPayloadNode(), "evidenceSentence", "evidence_sentence"),
                    blankToNull(mention.reason()),
                    previousDecisionId
            ));
            insertedInBatch.put(key, decisionId);
        }

        // 5) 신규 연결·기존 연결 해제된 review_cluster 카운트 재집계
        repository.refreshReviewClusterCounts(touchedClusterIds);
    }

    private void persistPreprocessedSourceRows(
            String fileId,
            String employeeId,
            JsonNode preprocessed,
            Map<String, String> sourceRowIdByRawRowId,
            Map<Integer, String> sourceRowIdByLine,
            Map<String, JsonNode> sourceRowCellsByRowId
    ) {
        if (preprocessed == null || !preprocessed.isObject()) {
            return;
        }
        JsonNode rowsNode = firstNonNull(preprocessed, "sourceRows", "source_rows");
        if (rowsNode == null || !rowsNode.isArray()) {
            return;
        }
        int syntheticLine = 1;
        for (JsonNode rowNode : rowsNode) {
            if (rowNode == null || !rowNode.isObject()) {
                continue;
            }
            String rawRowId = extractText(rowNode, "rowId", "row_id");
            Integer parsedLine = extractInt(rowNode, "line");
            if (parsedLine == null && rawRowId != null) {
                parsedLine = parseTrailingLine(rawRowId);
            }
            int line = parsedLine != null && parsedLine >= 0 ? parsedLine : syntheticLine++;

            String section = extractText(rowNode, "section");
            if (section == null) {
                section = "unknown";
            }
            String subsection = extractText(rowNode, "subsection", "sub_section");
            JsonNode cellsNode = rowNode.get("cells");
            String cellsJson = (cellsNode != null && cellsNode.isObject())
                    ? objectMapper.writeValueAsString(cellsNode)
                    : "{}";

            String canonicalId = fileId + ":" + line;
            String persistedId = repository.upsertSourceRow(
                    canonicalId,
                    fileId,
                    employeeId,
                    line,
                    section,
                    subsection,
                    cellsJson
            );
            sourceRowIdByLine.put(line, persistedId);
            if (rawRowId != null) {
                sourceRowIdByRawRowId.put(rawRowId, persistedId);
            }
            if (cellsNode != null && cellsNode.isObject()) {
                sourceRowCellsByRowId.put(persistedId, cellsNode);
            }
        }
    }

    private ResolvedSourceRow resolveOrCreateSourceRow(
            String fileId,
            String employeeId,
            AiNormalizedMention mention,
            Map<String, String> sourceRowIdByRawRowId,
            Map<Integer, String> sourceRowIdByLine,
            int fallbackLineCursor
    ) {
        String rawRowId = mention.rowId();
        String existingByRaw = sourceRowIdByRawRowId.get(rawRowId);
        if (existingByRaw != null) {
            return new ResolvedSourceRow(existingByRaw, fallbackLineCursor);
        }

        Integer parsedLine = parseTrailingLine(rawRowId);
        if (parsedLine != null) {
            String existingByLine = sourceRowIdByLine.get(parsedLine);
            if (existingByLine != null) {
                sourceRowIdByRawRowId.put(rawRowId, existingByLine);
                return new ResolvedSourceRow(existingByLine, fallbackLineCursor);
            }
            String created = repository.upsertSourceRow(
                    fileId + ":" + parsedLine,
                    fileId,
                    employeeId,
                    parsedLine,
                    inferSection(mention.type(), mention.sourceField()),
                    null,
                    "{}"
            );
            sourceRowIdByLine.put(parsedLine, created);
            sourceRowIdByRawRowId.put(rawRowId, created);
            return new ResolvedSourceRow(created, fallbackLineCursor);
        }

        int line = fallbackLineCursor;
        while (sourceRowIdByLine.containsKey(line)) {
            line++;
        }
        String created = repository.upsertSourceRow(
                fileId + ":" + line,
                fileId,
                employeeId,
                line,
                inferSection(mention.type(), mention.sourceField()),
                null,
                "{}"
        );
        sourceRowIdByLine.put(line, created);
        sourceRowIdByRawRowId.put(rawRowId, created);
        return new ResolvedSourceRow(created, line + 1);
    }

    private Map<String, JsonNode> indexPreprocessedMentions(JsonNode preprocessed) {
        if (preprocessed == null || !preprocessed.isObject()) {
            return Map.of();
        }
        JsonNode mentionsNode = preprocessed.get("mentions");
        if (mentionsNode == null || !mentionsNode.isArray()) {
            return Map.of();
        }
        Map<String, JsonNode> map = new LinkedHashMap<>();
        for (JsonNode node : mentionsNode) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String mentionId = extractText(node, "mentionId", "mention_id");
            if (mentionId != null) {
                map.put(mentionId, node);
            }
        }
        return map;
    }

    /**
     * 묶음 검토 키({@code review_cluster.cluster_key})를 계산한다.
     *
     * <p>JevRA-AI {@code src/normalize/alias.py}의 {@code _context_key} 규칙과 동일하게
     * {@code MEMBER_SKILL}은 {@code context.category}, {@code SKILLSET}은 {@code context.job}을
     * {@code |<contextKey>} 접미사로 붙여 서로 다른 표준 ID(예: {@code MS030} vs {@code MS118})가
     * 한 묶음으로 섞이지 않도록 분리한다.
     */
    private String resolveClusterKey(
            AiNormalizedMention mention,
            JsonNode mentionPayloadNode,
            JsonNode sourceRowCells
    ) {
        String baseKey = resolveBaseKey(mention, mentionPayloadNode);
        String contextKey = resolveContextKey(mention.type(), mentionPayloadNode, sourceRowCells);
        return contextKey.isEmpty() ? baseKey : baseKey + "|" + contextKey;
    }

    private static String resolveBaseKey(AiNormalizedMention mention, JsonNode mentionPayloadNode) {
        String payloadKey = extractText(mentionPayloadNode, "key");
        if (payloadKey != null) {
            return payloadKey;
        }
        String computed = LookupKeys.makeKey(mention.raw());
        if (!computed.isEmpty()) {
            return computed;
        }
        String fallback = mention.raw() == null ? "" : mention.raw().trim().toLowerCase(Locale.ROOT);
        return fallback.isEmpty() ? "_blank_" : fallback;
    }

    private static String resolveContextKey(
            AiEntityType entityType,
            JsonNode mentionPayloadNode,
            JsonNode sourceRowCells
    ) {
        if (entityType == null) {
            return "";
        }
        JsonNode contextNode = firstNonNull(mentionPayloadNode, "context");
        String rawContext = switch (entityType) {
            case MEMBER_SKILL -> {
                String fromContext = extractText(contextNode, "category");
                yield fromContext != null
                        ? fromContext
                        : extractText(sourceRowCells, "category", "기술분류", "카테고리");
            }
            case SKILLSET -> {
                String fromContext = extractText(contextNode, "job");
                yield fromContext != null
                        ? fromContext
                        : extractText(sourceRowCells, "job", "직무");
            }
            default -> null;
        };
        if (rawContext == null) {
            return "";
        }
        return LookupKeys.makeKey(rawContext);
    }

    private static String representativeText(AiNormalizedMention mention) {
        String raw = mention.raw();
        if (raw == null || raw.isBlank()) {
            return "(empty)";
        }
        return raw.trim();
    }

    private static String inferSection(AiEntityType type, String sourceField) {
        if (type == null) {
            return "unknown";
        }
        return switch (type) {
            case PROJECT, CLIENT, ROLE, SKILL, DOMAIN -> "project";
            case TEAM -> "assignment";
            case JOB, JOB_GRADE, SKILLSET -> "job";
            case MEMBER_SKILL -> "member_skill";
            case CERT_NAME -> "certification";
        };
    }

    private static Integer parseTrailingLine(String rawRowId) {
        if (rawRowId == null || rawRowId.isBlank()) {
            return null;
        }
        int colonIdx = rawRowId.lastIndexOf(':');
        if (colonIdx < 0 || colonIdx + 1 >= rawRowId.length()) {
            return null;
        }
        String suffix = rawRowId.substring(colonIdx + 1).trim();
        try {
            int line = Integer.parseInt(suffix);
            return line >= 0 ? line : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String serializeCandidates(List<AiMentionSuggestion> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) {
            return "[]";
        }
        List<DecisionCandidateItem> items = suggestions.stream()
                .map(s -> new DecisionCandidateItem(s.standardId(), s.name(), s.probability()))
                .toList();
        return objectMapper.writeValueAsString(items);
    }

    private String serializeMentionPayload(JsonNode mentionPayloadNode) {
        if (mentionPayloadNode == null || mentionPayloadNode.isNull()) {
            return null;
        }
        return objectMapper.writeValueAsString(mentionPayloadNode);
    }

    private static BigDecimal scaleConfidence(Double confidence) {
        if (confidence == null) {
            return null;
        }
        return BigDecimal.valueOf(confidence).setScale(4, RoundingMode.HALF_UP);
    }

    private static String resolveInitialModelDecision(AiNormalizedMention mention) {
        String standardId = blankToNull(mention.standardId());
        if (standardId != null) {
            return standardId;
        }
        if (mention.suggestions() != null && !mention.suggestions().isEmpty()) {
            return blankToNull(mention.suggestions().get(0).standardId());
        }
        return null;
    }

    private static JsonNode firstNonNull(JsonNode obj, String... fields) {
        if (obj == null || !obj.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode child = obj.get(field);
            if (child != null && !child.isNull()) {
                return child;
            }
        }
        return null;
    }

    private static String extractText(JsonNode obj, String... fields) {
        JsonNode node = firstNonNull(obj, fields);
        if (node == null || !node.isString()) {
            return null;
        }
        String trimmed = node.asString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Integer extractInt(JsonNode obj, String field) {
        JsonNode node = firstNonNull(obj, field);
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        return node.asInt();
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    private record DecisionFragmentKey(String sourceRowId, String sourceField, int fragmentIndexKey) {
    }

    private record ResolvedSourceRow(String sourceRowId, int nextFallbackLine) {
    }

    private record ClusterTargetKey(StandardEntityType entityType, String clusterKey)
            implements Comparable<ClusterTargetKey> {
        @Override
        public int compareTo(ClusterTargetKey other) {
            int cmp = this.entityType.name().compareTo(other.entityType.name());
            return cmp != 0 ? cmp : this.clusterKey.compareTo(other.clusterKey);
        }
    }

    private record PreparedDecision(
            AiNormalizedMention mention,
            String sourceRowId,
            StandardEntityType entityType,
            DecisionStatus status,
            DecisionMethod method,
            JsonNode mentionPayloadNode,
            ClusterTargetKey clusterTarget
    ) {
    }
}
