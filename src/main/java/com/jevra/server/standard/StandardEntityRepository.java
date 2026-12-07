package com.jevra.server.standard;

import com.jevra.server.standard.dto.StandardEntityItem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 표준 엔티티 마스터 11종 테이블 조회·검색·신규 등록 및 {@code standard_catalog_meta} 버전 관리 저장소.
 */
@Repository
public class StandardEntityRepository {

    private static final Pattern YEAR_MONTH_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}$");
    private static final Set<String> PROJECT_BUSINESS_TYPES = Set.of("구축", "고도화", "운영");
    private static final Set<String> CERT_TYPES = Set.of("국가인증", "국제인증", "Vendor인증", "기타");
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public StandardEntityRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public SearchResult search(StandardEntityType type, String query, int page, int size) {
        String trimmedQuery = query == null ? "" : query.trim();
        boolean hasQuery = !trimmedQuery.isEmpty();
        String likePattern = hasQuery ? "%" + escapeLike(trimmedQuery) + "%" : null;

        String fromClause = fromClauseFor(type);
        String whereClause = hasQuery ? " WHERE " + searchConditionFor(type) : "";
        String orderBy = orderByFor(type);

        List<Object> countParams = hasQuery ? searchParamsFor(type, likePattern) : List.of();
        Long total = jdbcClient.sql("SELECT COUNT(*) FROM " + fromClause + whereClause)
                .params(countParams)
                .query(Long.class)
                .single();
        long totalElements = total == null ? 0L : total;
        if (totalElements == 0L) {
            return new SearchResult(List.of(), 0L);
        }

        List<Object> listParams = new ArrayList<>(countParams);
        listParams.add(size);
        listParams.add((long) page * size);

        String selectSql = "SELECT " + selectColumnsFor(type)
                + " FROM " + fromClause
                + whereClause
                + " ORDER BY " + orderBy
                + " LIMIT ? OFFSET ?";
        List<StandardEntityItem> items = jdbcClient.sql(selectSql)
                .params(listParams)
                .query((rs, rowNum) -> mapEntityRow(type, rs))
                .list();
        return new SearchResult(items, totalElements);
    }

    public Optional<StandardEntityItem> findById(StandardEntityType type, String standardId) {
        String sql = "SELECT " + selectColumnsFor(type)
                + " FROM " + fromClauseFor(type)
                + " WHERE t.id = ?";
        return jdbcClient.sql(sql)
                .param(standardId)
                .query((rs, rowNum) -> mapEntityRow(type, rs))
                .optional();
    }

    /**
     * 표준 엔티티를 신규 등록하고 카탈로그 버전을 증가시킨다.
     * 호출자는 반드시 PostgreSQL 트랜잭션 내에서 호출해야 한다.
     */
    public CreatedStandardEntity create(StandardEntityType type, String rawName, Map<String, Object> rawAttributes) {
        String name = rawName.trim();
        Map<String, Object> attrs = rawAttributes == null ? Map.of() : rawAttributes;

        // 카탈로그 메타 행을 잠가 동시 신규 등록 시 ID 충돌과 버전 경합을 방지한다.
        lockCatalogMeta();

        // API-011 409: 같은 표준명(LookupKeys.makeKey 기준) 또는 활성 별칭과 겹치면 등록하지 않는다.
        // PROJECT는 ERD상 동명 프로젝트가 정상 데이터라(표준 목록에 같은 이름·연도 25건) 이름으로 막지 않는다.
        // MEMBER_SKILL은 (skill_name, tech_category_id) UNIQUE 제약이 막는다.
        if (type != StandardEntityType.PROJECT && type != StandardEntityType.MEMBER_SKILL) {
            findDuplicate(type, name).ifPresent(existing -> {
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("existingStandardId", existing.id());
                props.put("existingName", existing.name());
                throw StandardEntityException.conflict(
                        "STANDARD_ENTITY_DUPLICATE",
                        "이미 등록된 표준 엔티티입니다: " + type.name() + " (" + name + ")",
                        props
                );
            });
        }

        String newId = generateNextId(type);
        try {
            insertRow(type, newId, name, attrs);
        } catch (DuplicateKeyException e) {
            throw StandardEntityException.conflict(
                    "STANDARD_ENTITY_DUPLICATE",
                    "이미 등록된 표준 엔티티입니다: " + type.name() + " (" + name + ")"
            );
        } catch (DataIntegrityViolationException e) {
            throw StandardEntityException.badRequest(
                    "INVALID_STANDARD_ATTRIBUTES",
                    "표준 엔티티 속성이 스키마 제약과 맞지 않습니다: " + type.name()
            );
        }

        String catalogVersion = bumpCatalogVersion();
        StandardEntityItem item = findById(type, newId)
                .orElseThrow(() -> new IllegalStateException("방금 생성한 표준 엔티티를 조회하지 못했습니다: " + newId));
        return new CreatedStandardEntity(item, catalogVersion);
    }

    public String currentCatalogVersion() {
        return jdbcClient.sql("SELECT catalog_version FROM standard_catalog_meta WHERE id = 1")
                .query(String.class)
                .optional()
                .orElse("v1");
    }

    public String bumpCatalogVersion() {
        return jdbcClient.sql("""
                UPDATE standard_catalog_meta
                SET version_seq = version_seq + 1,
                    catalog_version = 'v' || (version_seq + 1),
                    updated_at = NOW()
                WHERE id = 1
                RETURNING catalog_version
                """)
                .query(String.class)
                .single();
    }

    private Optional<DuplicateMatch> findDuplicate(StandardEntityType type, String name) {
        String targetKey = LookupKeys.makeKey(name);
        // 테이블 이름은 enum 고정 상수만 사용한다. 대상 마스터가 작아 Java에서 LookupKeys.makeKey로 비교한다.
        List<DuplicateMatch> rows = jdbcClient.sql("SELECT id, name FROM " + type.tableName() + " ORDER BY id ASC")
                .query((rs, rowNum) -> new DuplicateMatch(rs.getString("id"), rs.getString("name")))
                .list();
        for (DuplicateMatch row : rows) {
            boolean matches = targetKey.isEmpty()
                    ? row.name().trim().equalsIgnoreCase(name)
                    : LookupKeys.makeKey(row.name()).equals(targetKey);
            if (matches) {
                return Optional.of(row);
            }
        }
        if (targetKey.isEmpty()) {
            return Optional.empty();
        }
        return jdbcClient.sql("""
                        SELECT t.id, t.name
                        FROM entity_alias ea
                        JOIN %s t ON t.id = ea.standard_id
                        WHERE ea.entity_type = ?
                          AND ea.lookup_key = ?
                          AND ea.is_active = TRUE
                        ORDER BY t.id ASC
                        LIMIT 1
                        """.formatted(type.tableName()))
                .params(type.name(), targetKey)
                .query((rs, rowNum) -> new DuplicateMatch(rs.getString("id"), rs.getString("name")))
                .optional();
    }

    private void lockCatalogMeta() {
        jdbcClient.sql("SELECT version_seq FROM standard_catalog_meta WHERE id = 1 FOR UPDATE")
                .query(Long.class)
                .single();
    }

    private String generateNextId(StandardEntityType type) {
        int prefixLen = type.idPrefix().length();
        String sql = "SELECT COALESCE(MAX(CAST(SUBSTRING(id FROM ?) AS INTEGER)), 0) FROM "
                + type.tableName()
                + " WHERE id ~ ?";
        Integer maxSeq = jdbcClient.sql(sql)
                .params(prefixLen + 1, "^" + type.idPrefix() + "[0-9]+$")
                .query(Integer.class)
                .single();
        int nextSeq = (maxSeq == null ? 0 : maxSeq) + 1;
        if (type == StandardEntityType.JOB_GRADE && nextSeq > 5) {
            throw StandardEntityException.badRequest(
                    "JOB_GRADE_LIMIT_EXCEEDED",
                    "JOB_GRADE는 G1~G5 범위만 허용됩니다."
            );
        }
        return type.formatId(nextSeq);
    }

    private void insertRow(StandardEntityType type, String id, String name, Map<String, Object> attrs) {
        switch (type) {
            case CLIENT -> jdbcClient.sql("""
                    INSERT INTO client (id, name, legal_name, english_abbreviation, group_name)
                    VALUES (?, ?, ?, ?, ?)
                    """)
                    .params(
                            id,
                            name,
                            optionalString(attrs, "legalName"),
                            optionalString(attrs, "englishAbbreviation"),
                            optionalString(attrs, "groupName")
                    )
                    .update();

            case PROJECT -> {
                String businessType = requireString(attrs, "businessType");
                if (!PROJECT_BUSINESS_TYPES.contains(businessType)) {
                    throw StandardEntityException.badRequest(
                            "INVALID_BUSINESS_TYPE",
                            "businessType은 구축, 고도화, 운영 중 하나여야 합니다: " + businessType
                    );
                }
                int projectYear = requireInt(attrs, "year");
                String startMonth = requireString(attrs, "contractStartMonth");
                validateYearMonth("contractStartMonth", startMonth);
                String endMonth = optionalString(attrs, "contractEndMonth");
                if (endMonth != null) {
                    validateYearMonth("contractEndMonth", endMonth);
                }
                boolean isInternal = optionalBoolean(attrs, "isInternal", false);
                jdbcClient.sql("""
                        INSERT INTO project (
                            id, name, program_key, business_type, stage,
                            project_year, contract_start_month, contract_end_month, is_internal
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                        .params(
                                id,
                                name,
                                optionalString(attrs, "programKey"),
                                businessType,
                                optionalString(attrs, "stage"),
                                projectYear,
                                startMonth,
                                endMonth,
                                isInternal
                        )
                        .update();
            }

            case DOMAIN -> jdbcClient.sql("INSERT INTO domain (id, name) VALUES (?, ?)")
                    .params(id, name)
                    .update();

            case ROLE -> jdbcClient.sql("INSERT INTO role (id, name) VALUES (?, ?)")
                    .params(id, name)
                    .update();

            case SKILL -> {
                String kind = requireString(attrs, "kind");
                List<String> koreanNames = optionalStringList(attrs, "koreanNames");
                String koreanNamesJson = writeJson(koreanNames);
                String vendorSkillId = optionalString(attrs, "vendorSkillId");
                String ownerClientId = optionalString(attrs, "ownerClientId");
                jdbcClient.sql("""
                        INSERT INTO skill (id, name, kind, korean_names, vendor_skill_id, owner_client_id)
                        VALUES (?, ?, ?, ?::jsonb, ?, ?)
                        """)
                        .params(id, name, kind, koreanNamesJson, vendorSkillId, ownerClientId)
                        .update();
            }

            case CERTIFICATION -> {
                String certType = requireString(attrs, "certType");
                if (!CERT_TYPES.contains(certType)) {
                    throw StandardEntityException.badRequest(
                            "INVALID_CERT_TYPE",
                            "certType은 국가인증, 국제인증, Vendor인증, 기타 중 하나여야 합니다: " + certType
                    );
                }
                String issuer = requireString(attrs, "issuer");
                jdbcClient.sql("""
                        INSERT INTO certification_master (id, name, cert_type, issuer)
                        VALUES (?, ?, ?, ?)
                        """)
                        .params(id, name, certType, issuer)
                        .update();
            }

            case TEAM -> {
                Integer fromYear = optionalInt(attrs, "fromYear");
                Integer toYear = optionalInt(attrs, "toYear");
                jdbcClient.sql("""
                        INSERT INTO team (id, name, parent_team_id, leader_employee_id, from_year, to_year)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                        .params(
                                id,
                                name,
                                optionalString(attrs, "parentTeamId"),
                                optionalString(attrs, "leaderEmployeeId"),
                                fromYear == null ? null : fromYear.shortValue(),
                                toYear == null ? null : toYear.shortValue()
                        )
                        .update();
            }

            case JOB -> jdbcClient.sql("INSERT INTO job (id, name, job_definition) VALUES (?, ?, ?)")
                    .params(id, name, optionalString(attrs, "jobDefinition"))
                    .update();

            case JOB_GRADE -> {
                int sortOrder = optionalInt(attrs, "sortOrder") != null
                        ? optionalInt(attrs, "sortOrder")
                        : Integer.parseInt(id.substring(1));
                jdbcClient.sql("INSERT INTO job_grade (id, name, sort_order) VALUES (?, ?, ?)")
                        .params(id, name, sortOrder)
                        .update();
            }

            case SKILLSET -> {
                String jobId = requireString(attrs, "jobId");
                jdbcClient.sql("INSERT INTO skillset (id, job_id, name, skillset_scope) VALUES (?, ?, ?, ?)")
                        .params(id, jobId, name, optionalString(attrs, "skillsetScope"))
                        .update();
            }

            case MEMBER_SKILL -> {
                String techCategoryId = resolveTechCategoryId(attrs);
                jdbcClient.sql("""
                        INSERT INTO member_skill_catalog (id, skill_name, tech_category_id)
                        VALUES (?, ?, ?)
                        """)
                        .params(id, name, techCategoryId)
                        .update();
            }
        }
    }

    private String resolveTechCategoryId(Map<String, Object> attrs) {
        String techCategoryId = optionalString(attrs, "techCategoryId");
        if (techCategoryId != null) {
            return techCategoryId;
        }
        String categoryName = optionalString(attrs, "category");
        if (categoryName != null) {
            return jdbcClient.sql("SELECT id FROM tech_category WHERE category = ?")
                    .param(categoryName)
                    .query(String.class)
                    .optional()
                    .orElseThrow(() -> StandardEntityException.badRequest(
                            "TECH_CATEGORY_NOT_FOUND",
                            "존재하지 않는 보유기술 분류(category)입니다: " + categoryName
                    ));
        }
        throw StandardEntityException.badRequest(
                "MISSING_ATTRIBUTE",
                "MEMBER_SKILL 등록에는 attributes.techCategoryId 또는 attributes.category가 필요합니다."
        );
    }

    private String fromClauseFor(StandardEntityType type) {
        if (type == StandardEntityType.MEMBER_SKILL) {
            return "member_skill_catalog t JOIN tech_category tc ON tc.id = t.tech_category_id";
        }
        return type.tableName() + " t";
    }

    private String selectColumnsFor(StandardEntityType type) {
        // API-009·010 activeAliasCount. entity_type 값은 enum 고정 상수만 사용한다.
        return columnsFor(type) + """
                , (SELECT COUNT(*) FROM entity_alias ea
                   WHERE ea.entity_type = '%s' AND ea.standard_id = t.id AND ea.is_active) AS active_alias_count
                """.formatted(type.name());
    }

    private String columnsFor(StandardEntityType type) {
        return switch (type) {
            case CLIENT -> "t.id, t.name, t.legal_name, t.english_abbreviation, t.group_name";
            case PROJECT -> """
                    t.id, t.name, t.program_key, t.business_type, t.stage,
                    t.project_year, t.contract_start_month, t.contract_end_month, t.is_internal
                    """;
            case DOMAIN, ROLE -> "t.id, t.name";
            case SKILL -> "t.id, t.name, t.kind, t.korean_names::text AS korean_names, t.vendor_skill_id, t.owner_client_id";
            case CERTIFICATION -> "t.id, t.name, t.cert_type, t.issuer";
            case TEAM -> "t.id, t.name, t.parent_team_id, t.leader_employee_id, t.from_year, t.to_year";
            case JOB -> "t.id, t.name, t.job_definition";
            case JOB_GRADE -> "t.id, t.name, t.sort_order";
            case SKILLSET -> "t.id, t.name, t.job_id, t.skillset_scope";
            case MEMBER_SKILL -> "t.id, t.skill_name AS name, t.tech_category_id, tc.category";
        };
    }

    private String searchConditionFor(StandardEntityType type) {
        String aliasMatch = """
                EXISTS (
                    SELECT 1 FROM entity_alias ea
                    WHERE ea.entity_type = ?
                      AND ea.standard_id = t.id
                      AND ea.is_active = TRUE
                      AND (ea.alias_text ILIKE ? ESCAPE '\\' OR ea.lookup_key ILIKE ? ESCAPE '\\')
                )
                """;
        return switch (type) {
            case CLIENT -> "(t.id ILIKE ? ESCAPE '\\' OR t.name ILIKE ? ESCAPE '\\'"
                    + " OR COALESCE(t.legal_name, '') ILIKE ? ESCAPE '\\'"
                    + " OR COALESCE(t.english_abbreviation, '') ILIKE ? ESCAPE '\\'"
                    + " OR COALESCE(t.group_name, '') ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
            case PROJECT -> "(t.id ILIKE ? ESCAPE '\\' OR t.name ILIKE ? ESCAPE '\\'"
                    + " OR COALESCE(t.program_key, '') ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
            case SKILL -> "(t.id ILIKE ? ESCAPE '\\' OR t.name ILIKE ? ESCAPE '\\'"
                    + " OR t.korean_names::text ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
            case CERTIFICATION -> "(t.id ILIKE ? ESCAPE '\\' OR t.name ILIKE ? ESCAPE '\\'"
                    + " OR t.issuer ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
            case MEMBER_SKILL -> "(t.id ILIKE ? ESCAPE '\\' OR t.skill_name ILIKE ? ESCAPE '\\'"
                    + " OR tc.category ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
            case DOMAIN, ROLE, TEAM, JOB, JOB_GRADE, SKILLSET ->
                    "(t.id ILIKE ? ESCAPE '\\' OR t.name ILIKE ? ESCAPE '\\' OR " + aliasMatch + ")";
        };
    }

    private List<Object> searchParamsFor(StandardEntityType type, String likePattern) {
        List<Object> params = new ArrayList<>();
        int directLikeCount = switch (type) {
            case CLIENT -> 5;
            case PROJECT, SKILL, CERTIFICATION, MEMBER_SKILL -> 3;
            case DOMAIN, ROLE, TEAM, JOB, JOB_GRADE, SKILLSET -> 2;
        };
        for (int i = 0; i < directLikeCount; i++) {
            params.add(likePattern);
        }
        params.add(type.name());
        params.add(likePattern);
        params.add(likePattern);
        return params;
    }

    private String orderByFor(StandardEntityType type) {
        if (type == StandardEntityType.JOB_GRADE) {
            return "t.sort_order ASC, t.id ASC";
        }
        return "t.id ASC";
    }

    private StandardEntityItem mapEntityRow(StandardEntityType type, ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        String name = rs.getString("name");
        Map<String, Object> attrs = new LinkedHashMap<>();

        switch (type) {
            case CLIENT -> {
                attrs.put("legalName", rs.getString("legal_name"));
                attrs.put("englishAbbreviation", rs.getString("english_abbreviation"));
                attrs.put("groupName", rs.getString("group_name"));
            }
            case PROJECT -> {
                attrs.put("programKey", rs.getString("program_key"));
                attrs.put("businessType", rs.getString("business_type"));
                attrs.put("stage", rs.getString("stage"));
                attrs.put("year", rs.getInt("project_year"));
                attrs.put("contractStartMonth", trimOrNull(rs.getString("contract_start_month")));
                attrs.put("contractEndMonth", trimOrNull(rs.getString("contract_end_month")));
                attrs.put("isInternal", rs.getBoolean("is_internal"));
            }
            case DOMAIN, ROLE -> {
                // 추가 속성 없음
            }
            case SKILL -> {
                attrs.put("kind", rs.getString("kind"));
                attrs.put("koreanNames", parseStringList(rs.getString("korean_names")));
                attrs.put("vendorSkillId", rs.getString("vendor_skill_id"));
                attrs.put("ownerClientId", rs.getString("owner_client_id"));
            }
            case CERTIFICATION -> {
                attrs.put("certType", rs.getString("cert_type"));
                attrs.put("issuer", rs.getString("issuer"));
            }
            case TEAM -> {
                attrs.put("parentTeamId", rs.getString("parent_team_id"));
                attrs.put("leaderEmployeeId", rs.getString("leader_employee_id"));
                attrs.put("fromYear", rs.getObject("from_year", Integer.class));
                attrs.put("toYear", rs.getObject("to_year", Integer.class));
            }
            case JOB -> attrs.put("jobDefinition", rs.getString("job_definition"));
            case JOB_GRADE -> attrs.put("sortOrder", rs.getInt("sort_order"));
            case SKILLSET -> {
                attrs.put("jobId", rs.getString("job_id"));
                attrs.put("skillsetScope", rs.getString("skillset_scope"));
            }
            case MEMBER_SKILL -> {
                attrs.put("techCategoryId", rs.getString("tech_category_id"));
                attrs.put("category", rs.getString("category"));
            }
        }
        return new StandardEntityItem(type, id, name, Collections.unmodifiableMap(attrs),
                rs.getLong("active_alias_count"));
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return objectMapper.readValue(json, STRING_LIST_TYPE);
    }

    private String writeJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static String trimOrNull(String value) {
        return value == null ? null : value.trim();
    }

    private static String requireString(Map<String, Object> attrs, String key) {
        String value = optionalString(attrs, key);
        if (value == null) {
            throw StandardEntityException.badRequest(
                    "MISSING_ATTRIBUTE",
                    "필수 속성이 누락되었습니다: attributes." + key
            );
        }
        return value;
    }

    private static String optionalString(Map<String, Object> attrs, String key) {
        Object value = attrs.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private static int requireInt(Map<String, Object> attrs, String key) {
        Integer value = optionalInt(attrs, key);
        if (value == null) {
            throw StandardEntityException.badRequest(
                    "MISSING_ATTRIBUTE",
                    "필수 정수 속성이 누락되었습니다: attributes." + key
            );
        }
        return value;
    }

    private static Integer optionalInt(Map<String, Object> attrs, String key) {
        Object value = attrs.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw StandardEntityException.badRequest(
                    "INVALID_ATTRIBUTE_TYPE",
                    "정수 형식이어야 합니다: attributes." + key
            );
        }
    }

    private static boolean optionalBoolean(Map<String, Object> attrs, String key, boolean defaultValue) {
        Object value = attrs.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(value.toString().trim());
    }

    private static List<String> optionalStringList(Map<String, Object> attrs, String key) {
        Object value = attrs.get(key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw StandardEntityException.badRequest(
                    "INVALID_ATTRIBUTE_TYPE",
                    "문자열 배열이어야 합니다: attributes." + key
            );
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                String text = item.toString().trim();
                if (!text.isEmpty()) {
                    result.add(text);
                }
            }
        }
        return result;
    }

    private static void validateYearMonth(String fieldName, String value) {
        if (!YEAR_MONTH_PATTERN.matcher(value).matches()) {
            throw StandardEntityException.badRequest(
                    "INVALID_YEAR_MONTH",
                    fieldName + "는 YYYY-MM 형식이어야 합니다: " + value
            );
        }
    }

    public record SearchResult(List<StandardEntityItem> items, long totalElements) {
    }

    public record CreatedStandardEntity(StandardEntityItem item, String catalogVersion) {
    }

    private record DuplicateMatch(String id, String name) {
    }
}
