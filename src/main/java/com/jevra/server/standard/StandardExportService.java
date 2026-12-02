package com.jevra.server.standard;

import com.jevra.server.standard.dto.StandardsExportResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * AI 서버용 표준·별칭 전체 내보내기 서비스 ({@code GET /internal/api/v1/standards/export}, API-049).
 *
 * <p>{@code JevRA-AI/src/standards.py#from_erd} 및 {@code JevRA-AI/src/normalize/alias.py#_put_be}
 * 계약에 맞춰 ERD 테이블·컬럼명 그대로 내보낸다:
 * <ul>
 *   <li>{@code certification_master}, {@code member_skill_catalog} (AI {@code from_erd}가 변환)</li>
 *   <li>{@code project.contract_start_month}/{@code contract_end_month} (AI {@code from_erd}가 {@code start_date}/{@code end_date}로 보강)</li>
 *   <li>{@code skill.korean_names} (JSON 배열)</li>
 *   <li>{@code entity_alias} (비활성 행 포함, {@code CERTIFICATION -> CERT_NAME} AI 유형명 매핑,
 *       비활성 행 선행 → 활성 행 후행 정렬로 동일 키 재활성화 덮어쓰기 보장)</li>
 * </ul>
 */
@Service
public class StandardExportService {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final StandardProperties properties;
    private final StandardEntityRepository entityRepository;

    public StandardExportService(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            StandardProperties properties,
            StandardEntityRepository entityRepository
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.entityRepository = entityRepository;
    }

    public void verifyBearerToken(String authorizationHeader) {
        String configuredToken = properties.exportToken();
        if (configuredToken == null || configuredToken.isBlank()) {
            throw StandardEntityException.serviceUnavailable(
                    "STANDARDS_EXPORT_NOT_CONFIGURED",
                    "내부 표준 내보내기 인증 토큰이 설정되지 않았습니다."
            );
        }
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER_PREFIX)) {
            throw StandardEntityException.unauthorized(
                    "INVALID_STANDARDS_TOKEN",
                    "Bearer 인증 토큰이 필요합니다."
            );
        }
        String provided = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        boolean matched = MessageDigest.isEqual(
                configuredToken.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
        if (!matched) {
            throw StandardEntityException.unauthorized(
                    "INVALID_STANDARDS_TOKEN",
                    "유효하지 않은 내부 표준 내보내기 토큰입니다."
            );
        }
    }

    @Transactional(readOnly = true)
    public StandardsExportResponse exportAll() {
        String version = entityRepository.currentCatalogVersion();

        List<Map<String, Object>> clients = exportClients();
        List<Map<String, Object>> projects = exportProjects();
        List<Map<String, Object>> projectDomains = exportProjectDomains();
        List<Map<String, Object>> projectClients = exportProjectClients();
        List<Map<String, Object>> domains = exportDomains();
        List<Map<String, Object>> skills = exportSkills();
        List<Map<String, Object>> roles = exportRoles();
        List<Map<String, Object>> jobs = exportJobs();
        List<Map<String, Object>> jobGrades = exportJobGrades();
        List<Map<String, Object>> skillsets = exportSkillsets();
        List<Map<String, Object>> teams = exportTeams();
        List<Map<String, Object>> techCategories = exportTechCategories();
        List<Map<String, Object>> memberSkillCatalog = exportMemberSkillCatalog();
        List<Map<String, Object>> certificationMaster = exportCertificationMaster();
        List<Map<String, Object>> entityAliases = exportEntityAliases();

        Map<String, Object> standard = new LinkedHashMap<>();
        standard.put("client", clients);
        standard.put("project", projects);
        standard.put("project_domain", projectDomains);
        standard.put("project_client", projectClients);
        standard.put("domain", domains);
        standard.put("skill", skills);
        standard.put("role", roles);
        standard.put("job", jobs);
        standard.put("job_grade", jobGrades);
        standard.put("skillset", skillsets);
        standard.put("team", teams);
        standard.put("tech_category", techCategories);
        standard.put("member_skill_catalog", memberSkillCatalog);
        standard.put("certification_master", certificationMaster);

        // AI standards.apply는 14개 표준 표가 모두 비어 있지 않아야 적용하므로 누락 시 503으로 차단한다.
        for (Map.Entry<String, Object> entry : standard.entrySet()) {
            if (entry.getValue() instanceof List<?> list && list.isEmpty()) {
                throw StandardEntityException.serviceUnavailable(
                        "STANDARDS_NOT_READY",
                        "표준 마스터 데이터가 준비되지 않았습니다: " + entry.getKey()
                );
            }
        }

        standard.put("entity_alias", entityAliases);
        return new StandardsExportResponse(version, standard);
    }

    private List<Map<String, Object>> exportClients() {
        return jdbcClient.sql("""
                SELECT id, name, legal_name, english_abbreviation, group_name
                FROM client
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("legal_name", rs.getString("legal_name"));
                    row.put("english_abbreviation", rs.getString("english_abbreviation"));
                    row.put("group_name", rs.getString("group_name"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportProjects() {
        return jdbcClient.sql("""
                SELECT id, name, program_key, business_type, stage,
                       project_year, contract_start_month, contract_end_month, is_internal
                FROM project
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("program_key", rs.getString("program_key"));
                    row.put("business_type", rs.getString("business_type"));
                    row.put("stage", rs.getString("stage"));
                    row.put("project_year", rs.getInt("project_year"));
                    row.put("contract_start_month", trimOrNull(rs.getString("contract_start_month")));
                    row.put("contract_end_month", trimOrNull(rs.getString("contract_end_month")));
                    row.put("is_internal", rs.getBoolean("is_internal"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportProjectDomains() {
        return jdbcClient.sql("""
                SELECT DISTINCT project_id, domain_id
                FROM project_domain
                WHERE is_active = TRUE
                ORDER BY project_id ASC, domain_id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("project_id", rs.getString("project_id"));
                    row.put("domain_id", rs.getString("domain_id"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportProjectClients() {
        return jdbcClient.sql("""
                SELECT DISTINCT project_id, client_id, relationship_kind
                FROM project_client
                WHERE is_active = TRUE
                ORDER BY project_id ASC, client_id ASC, relationship_kind ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("project_id", rs.getString("project_id"));
                    row.put("client_id", rs.getString("client_id"));
                    row.put("relationship_kind", rs.getString("relationship_kind"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportDomains() {
        return jdbcClient.sql("SELECT id, name FROM domain ORDER BY id ASC")
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportSkills() {
        return jdbcClient.sql("""
                SELECT id, name, kind, korean_names::text AS korean_names, vendor_skill_id, owner_client_id
                FROM skill
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("kind", rs.getString("kind"));
                    row.put("korean_names", parseStringList(rs.getString("korean_names")));
                    row.put("vendor_skill_id", rs.getString("vendor_skill_id"));
                    row.put("owner_client_id", rs.getString("owner_client_id"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportRoles() {
        return jdbcClient.sql("SELECT id, name FROM role ORDER BY id ASC")
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportJobs() {
        return jdbcClient.sql("SELECT id, name, job_definition FROM job ORDER BY id ASC")
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("job_definition", rs.getString("job_definition"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportJobGrades() {
        return jdbcClient.sql("SELECT id, name, sort_order FROM job_grade ORDER BY sort_order ASC, id ASC")
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("sort_order", rs.getInt("sort_order"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportSkillsets() {
        return jdbcClient.sql("SELECT id, job_id, name, skillset_scope FROM skillset ORDER BY id ASC")
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("job_id", rs.getString("job_id"));
                    row.put("name", rs.getString("name"));
                    row.put("skillset_scope", rs.getString("skillset_scope"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportTeams() {
        return jdbcClient.sql("""
                SELECT id, name, parent_team_id, leader_employee_id, from_year, to_year
                FROM team
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("parent_team_id", rs.getString("parent_team_id"));
                    row.put("leader_employee_id", rs.getString("leader_employee_id"));
                    row.put("from_year", rs.getObject("from_year", Integer.class));
                    row.put("to_year", rs.getObject("to_year", Integer.class));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportTechCategories() {
        Map<String, List<String>> skillsetsByCategory = new LinkedHashMap<>();
        jdbcClient.sql("""
                SELECT tcs.tech_category_id, s.name AS skillset_name
                FROM tech_category_skillset tcs
                JOIN skillset s ON s.id = tcs.skillset_id
                ORDER BY tcs.tech_category_id ASC, s.id ASC
                """)
                .query((rs, rowNum) -> {
                    skillsetsByCategory
                            .computeIfAbsent(rs.getString("tech_category_id"), key -> new ArrayList<>())
                            .add(rs.getString("skillset_name"));
                    return null;
                })
                .list();

        return jdbcClient.sql("SELECT id, category FROM tech_category ORDER BY id ASC")
                .query((rs, rowNum) -> {
                    String id = rs.getString("id");
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    row.put("category", rs.getString("category"));
                    row.put("skillsets", skillsetsByCategory.getOrDefault(id, List.of()));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportMemberSkillCatalog() {
        return jdbcClient.sql("""
                SELECT id, skill_name, tech_category_id, skill_id
                FROM member_skill_catalog
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("skill_name", rs.getString("skill_name"));
                    row.put("tech_category_id", rs.getString("tech_category_id"));
                    row.put("skill_id", rs.getString("skill_id"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportCertificationMaster() {
        return jdbcClient.sql("""
                SELECT id, name, cert_type, issuer
                FROM certification_master
                ORDER BY id ASC
                """)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("name", rs.getString("name"));
                    row.put("cert_type", rs.getString("cert_type"));
                    row.put("issuer", rs.getString("issuer"));
                    return row;
                })
                .list();
    }

    private List<Map<String, Object>> exportEntityAliases() {
        // 비활성(false) 행을 먼저, 활성(true) 행을 나중에 배치해 동일 키 재등록 시 활성 행이 최종 승자가 되도록 보장한다.
        return jdbcClient.sql("""
                SELECT id, entity_type, standard_id, alias_text, lookup_key, context_key, source, is_active
                FROM entity_alias
                ORDER BY is_active ASC, deactivated_at ASC NULLS LAST, id ASC
                """)
                .query((rs, rowNum) -> {
                    StandardEntityType dbType = StandardEntityType.valueOf(rs.getString("entity_type"));
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("entity_type", dbType.aiEntityType());
                    row.put("standard_id", rs.getString("standard_id"));
                    String aliasText = rs.getString("alias_text");
                    String lookupKey = rs.getString("lookup_key");
                    row.put("alias_text", aliasText);
                    // BE가 alias_text로 만든 키(API-013 수동 추가)는 비워 보낸다. API-049 명세대로 AI가 유형별 규칙
                    // (고객사 법인 표기 제거, 기술 버전 제거 등)으로 다시 만든다. AI가 준 키(HR 확정 aliases[])는 그대로 보낸다.
                    row.put("lookup_key", lookupKey.equals(LookupKeys.makeKey(aliasText)) ? null : lookupKey);
                    row.put("context_key", rs.getString("context_key"));
                    row.put("source", rs.getString("source"));
                    row.put("is_active", rs.getBoolean("is_active"));
                    return row;
                })
                .list();
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return objectMapper.readValue(json, STRING_LIST_TYPE);
    }

    private static String trimOrNull(String value) {
        return value == null ? null : value.trim();
    }
}
