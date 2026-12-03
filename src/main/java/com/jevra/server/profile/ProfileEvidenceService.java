package com.jevra.server.profile;

import com.jevra.server.profile.dto.EvidenceDetailResponse;
import com.jevra.server.profile.dto.SourceRowDetailResponse;
import com.jevra.server.user.Role;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 원문 근거 상세 발췌(API-040) 및 원본 파일 특정 행 조회(API-041) 서비스 (#110, JEV-170).
 */
@Service
@Transactional(readOnly = true)
public class ProfileEvidenceService {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final ProfileAccessScope accessScope;
    private final ObjectMapper objectMapper;

    public ProfileEvidenceService(
            JdbcClient jdbcClient,
            ProfileAccessScope accessScope,
            ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.accessScope = accessScope;
        this.objectMapper = objectMapper;
    }

    /**
     * API-040: 근거 상세 및 원문 발췌 조회.
     *
     * <p>{@code decision_log.id}를 우선 조회하고, 판정 없이 행 단위로 연결된 항목(핵심역량·포상 등)은
     * {@code source_row.id}로도 폴백 조회한다.
     */
    public EvidenceDetailResponse getEvidence(Jwt jwt, String evidenceId) {
        String id = trimToNull(evidenceId);
        if (id == null) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "evidenceId는 필수입니다.");
        }

        Optional<DecisionEvidenceRow> decisionOpt = jdbcClient.sql("""
                SELECT dl.id AS decision_id,
                       sr.employee_id,
                       dl.entity_type,
                       dl.standard_id,
                       dl.status,
                       dl.method,
                       dl.confidence,
                       dl.raw_text,
                       dl.evidence_sentence,
                       sr.id AS source_row_id,
                       sr.file_id,
                       sr.line,
                       sr.section,
                       sr.subsection,
                       sr.cells::text AS cells_json
                FROM decision_log dl
                JOIN source_row sr ON sr.id = dl.source_row_id
                WHERE dl.id = ?
                """)
                .param(id)
                .query((rs, rowNum) -> new DecisionEvidenceRow(
                        rs.getString("decision_id"),
                        rs.getString("employee_id"),
                        rs.getString("entity_type"),
                        rs.getString("standard_id"),
                        rs.getString("status"),
                        rs.getString("method"),
                        rs.getBigDecimal("confidence"),
                        rs.getString("raw_text"),
                        rs.getString("evidence_sentence"),
                        rs.getString("source_row_id"),
                        rs.getString("file_id"),
                        rs.getInt("line"),
                        rs.getString("section"),
                        rs.getString("subsection"),
                        rs.getString("cells_json")
                ))
                .optional();

        Role role = ProfileAccessScope.extractRole(jwt);
        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);

        if (decisionOpt.isPresent()) {
            DecisionEvidenceRow row = decisionOpt.get();
            if (!scope.allows(row.employeeId())) {
                throw ProfileFileException.forbidden("해당 구성원의 근거 정보에 접근할 권한이 없습니다.");
            }
            String excerpt = resolveExcerpt(row.evidenceSentence(), role == Role.PM ? null : row.cellsJson(), row.rawText());
            return new EvidenceDetailResponse(
                    id,
                    row.decisionId(),
                    row.employeeId(),
                    row.entityType(),
                    row.standardId(),
                    row.status(),
                    row.method(),
                    row.confidence(),
                    row.rawText(),
                    row.sourceRowId(),
                    row.fileId(),
                    row.line(),
                    row.section(),
                    row.subsection(),
                    excerpt
            );
        }

        SourceRowRecord row = findSourceRow(id)
                .orElseThrow(() -> ProfileFileException.evidenceNotFound(id));
        if (role == Role.PM) {
            throw ProfileFileException.forbidden("원본 파일 행 조회 권한이 없습니다.");
        }
        if (!scope.allows(row.employeeId())) {
            throw ProfileFileException.forbidden("해당 구성원의 근거 정보에 접근할 권한이 없습니다.");
        }
        String excerpt = resolveExcerpt(null, row.cellsJson(), null);
        return new EvidenceDetailResponse(
                id,
                null,
                row.employeeId(),
                null,
                null,
                null,
                "SOURCE_ROW",
                null,
                null,
                row.sourceRowId(),
                row.fileId(),
                row.line(),
                row.section(),
                row.subsection(),
                excerpt
        );
    }

    /**
     * API-041: 원본 파일 특정 행 전체 셀 조회.
     *
     * <p>{@code HR}(전체), {@code TEAM_LEAD}(담당 팀원+본인), {@code EMPLOYEE}(본인)만 허용하며
     * {@code PM} 및 범위 밖 직원 접근은 {@code 403 AUTH_FORBIDDEN}으로 차단한다.
     */
    public SourceRowDetailResponse getSourceRow(Jwt jwt, String sourceRowId) {
        Role role = ProfileAccessScope.extractRole(jwt);
        if (role == Role.PM) {
            throw ProfileFileException.forbidden("원본 파일 행 조회 권한이 없습니다.");
        }

        String id = trimToNull(sourceRowId);
        if (id == null) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "sourceRowId는 필수입니다.");
        }

        SourceRowRecord row = findSourceRow(id)
                .orElseThrow(() -> ProfileFileException.sourceRowNotFound(id));

        ProfileAccessScope.Scope scope = accessScope.resolve(jwt);
        if (!scope.allows(row.employeeId())) {
            throw ProfileFileException.forbidden("해당 구성원의 원본 파일 행에 접근할 권한이 없습니다.");
        }

        return new SourceRowDetailResponse(
                row.sourceRowId(),
                row.fileId(),
                row.employeeId(),
                row.line(),
                row.section(),
                row.subsection(),
                parseCells(row.cellsJson())
        );
    }

    private Optional<SourceRowRecord> findSourceRow(String sourceRowId) {
        return jdbcClient.sql("""
                SELECT id AS source_row_id,
                       file_id,
                       employee_id,
                       line,
                       section,
                       subsection,
                       cells::text AS cells_json
                FROM source_row
                WHERE id = ?
                """)
                .param(sourceRowId)
                .query((rs, rowNum) -> new SourceRowRecord(
                        rs.getString("source_row_id"),
                        rs.getString("file_id"),
                        rs.getString("employee_id"),
                        rs.getInt("line"),
                        rs.getString("section"),
                        rs.getString("subsection"),
                        rs.getString("cells_json")
                ))
                .optional();
    }

    private String resolveExcerpt(String evidenceSentence, String cellsJson, String rawText) {
        String sentence = trimToNull(evidenceSentence);
        if (sentence != null) {
            return sentence;
        }
        Map<String, Object> cells = parseCells(cellsJson);
        if (!cells.isEmpty()) {
            String formatted = cells.entrySet().stream()
                    .filter(e -> e.getValue() != null && !String.valueOf(e.getValue()).isBlank())
                    .map(e -> e.getKey() + ": " + e.getValue())
                    .collect(Collectors.joining(" | "));
            if (!formatted.isBlank()) {
                return formatted;
            }
        }
        return trimToNull(rawText);
    }

    private Map<String, Object> parseCells(String cellsJson) {
        if (cellsJson == null || cellsJson.isBlank()) {
            return Map.of();
        }
        try {
            LinkedHashMap<String, Object> parsed = objectMapper.readValue(cellsJson, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record DecisionEvidenceRow(
            String decisionId,
            String employeeId,
            String entityType,
            String standardId,
            String status,
            String method,
            BigDecimal confidence,
            String rawText,
            String evidenceSentence,
            String sourceRowId,
            String fileId,
            int line,
            String section,
            String subsection,
            String cellsJson
    ) {
    }

    private record SourceRowRecord(
            String sourceRowId,
            String fileId,
            String employeeId,
            int line,
            String section,
            String subsection,
            String cellsJson
    ) {
    }
}
