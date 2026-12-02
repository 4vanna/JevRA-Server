package com.jevra.server.standard;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * {@code standard.yml}(14개 섹션)을 PostgreSQL 표준 마스터·분류·공식 관계 테이블에 멱등 적재한다.
 *
 * <p>{@code docs/erd/standard-yml-db-mapping.md} 기준:
 * <ul>
 *   <li>8개 마스터의 섹션명 필드({@code client}, {@code domain}, {@code skill}, {@code role},
 *       {@code job}, {@code job_grade}, {@code skillset}, {@code team})를 {@code name} 컬럼으로 매핑한다.</li>
 *   <li>{@code project.start_date}/{@code end_date}를 {@code contract_start_month}/{@code contract_end_month}로 매핑하고
 *       {@code project.skill_ids}는 {@code project_skill}에 적재하지 않는다.</li>
 *   <li>{@code job_grade.sort_order}는 {@code G1~G5}에서 {@code 1~5}로 자동 파생한다.</li>
 *   <li>모든 INSERT는 {@code ON CONFLICT DO NOTHING}으로 멱등 처리해 재실행 시 기존 운영 보강 값
 *       ({@code skill.korean_names}, {@code team.leader_employee_id} 등)을 덮어쓰지 않는다.</li>
 * </ul>
 */
@Service
public class StandardSeedLoader {

    private static final Logger log = LoggerFactory.getLogger(StandardSeedLoader.class);
    private static final int BATCH_SIZE = 500;
    private static final int MAX_YAML_CODE_POINTS = 10 * 1024 * 1024;

    private final JdbcTemplate jdbcTemplate;
    private final ResourceLoader resourceLoader;
    private final StandardProperties properties;

    public StandardSeedLoader(
            JdbcTemplate jdbcTemplate,
            ResourceLoader resourceLoader,
            StandardProperties properties
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    @Transactional
    public SeedSummary loadConfiguredSeed() {
        Resource resource = resourceLoader.getResource(properties.seedLocation());
        return loadFromResource(resource);
    }

    @Transactional
    public SeedSummary loadFromResource(Resource resource) {
        Map<String, List<Map<String, Object>>> yaml = parseYaml(resource);

        List<Map<String, Object>> clients = requireSection(yaml, "client");
        List<Map<String, Object>> projects = requireSection(yaml, "project");
        List<Map<String, Object>> domains = requireSection(yaml, "domain");
        List<Map<String, Object>> roles = requireSection(yaml, "role");
        List<Map<String, Object>> skills = requireSection(yaml, "skill");
        List<Map<String, Object>> jobs = requireSection(yaml, "job");
        List<Map<String, Object>> jobGrades = requireSection(yaml, "job_grade");
        List<Map<String, Object>> skillsets = requireSection(yaml, "skillset");
        List<Map<String, Object>> teams = requireSection(yaml, "team");
        List<Map<String, Object>> techCategories = requireSection(yaml, "tech_category");
        List<Map<String, Object>> memberSkills = requireSection(yaml, "member_skill");
        List<Map<String, Object>> certifications = requireSection(yaml, "certification");
        List<Map<String, Object>> projectDomains = requireSection(yaml, "project_domain");
        List<Map<String, Object>> projectClients = requireSection(yaml, "project_client");

        seedClients(clients);
        seedProjects(projects);
        seedDomains(domains);
        seedRoles(roles);
        seedSkills(skills);
        seedJobs(jobs);
        seedJobGrades(jobGrades);
        seedSkillsets(skillsets);
        seedTeams(teams);
        seedTechCategories(techCategories);

        Map<String, String> skillsetIdByName = new HashMap<>();
        for (Map<String, Object> row : skillsets) {
            skillsetIdByName.put(requireText(row, "skillset"), requireText(row, "id"));
        }
        int techCategorySkillsetCount = seedTechCategorySkillsets(techCategories, skillsetIdByName);

        Map<String, String> techCategoryIdByName = new HashMap<>();
        for (Map<String, Object> row : techCategories) {
            techCategoryIdByName.put(requireText(row, "category"), requireText(row, "id"));
        }
        seedMemberSkills(memberSkills, techCategoryIdByName);
        seedCertifications(certifications);
        seedProjectDomains(projectDomains);
        seedProjectClients(projectClients);

        SeedSummary summary = new SeedSummary(
                clients.size(),
                projects.size(),
                domains.size(),
                roles.size(),
                skills.size(),
                jobs.size(),
                jobGrades.size(),
                skillsets.size(),
                teams.size(),
                techCategories.size(),
                techCategorySkillsetCount,
                memberSkills.size(),
                certifications.size(),
                projectDomains.size(),
                projectClients.size()
        );
        log.info("표준 마스터 Seed 적재 완료: {}", summary);
        return summary;
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<Map<String, Object>>> parseYaml(Resource resource) {
        if (!resource.exists()) {
            throw new IllegalStateException("standard.yml 시드 리소스를 찾을 수 없습니다: " + resource);
        }
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(MAX_YAML_CODE_POINTS);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        try (var reader = new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8)) {
            Object loaded = yaml.load(reader);
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new IllegalStateException("standard.yml 최상위 구조가 매핑이 아닙니다.");
            }
            return (Map<String, List<Map<String, Object>>>) map;
        } catch (IOException e) {
            throw new UncheckedIOException("standard.yml을 읽지 못했습니다: " + resource, e);
        }
    }

    private void seedClients(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO client (id, name, legal_name, english_abbreviation, group_name)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "client"));
            ps.setString(3, optionalText(row, "legal_name"));
            ps.setString(4, optionalText(row, "english_abbreviation"));
            ps.setString(5, optionalText(row, "group_name"));
        });
    }

    private void seedProjects(List<Map<String, Object>> rows) {
        // project.skill_ids는 가상 프로필 생성용 설계값이므로 project_skill에 적재하지 않는다.
        String sql = """
                INSERT INTO project (
                    id, name, program_key, business_type, stage,
                    project_year, contract_start_month, contract_end_month, is_internal
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "name"));
            ps.setString(3, optionalText(row, "program_key"));
            ps.setString(4, requireText(row, "business_type"));
            ps.setString(5, optionalText(row, "stage"));
            ps.setInt(6, requireInt(row, "project_year"));
            ps.setString(7, requireText(row, "start_date"));
            ps.setString(8, optionalText(row, "end_date"));
            ps.setBoolean(9, Boolean.TRUE.equals(row.get("is_internal")));
        });
    }

    private void seedDomains(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO domain (id, name)
                VALUES (?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "domain"));
        });
    }

    private void seedRoles(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO role (id, name)
                VALUES (?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "role"));
        });
    }

    private void seedSkills(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO skill (id, name, kind, korean_names)
                VALUES (?, ?, ?, '[]'::jsonb)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "skill"));
            ps.setString(3, requireText(row, "kind"));
        });
    }

    private void seedJobs(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO job (id, name, job_definition)
                VALUES (?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "job"));
            ps.setString(3, optionalText(row, "job_definition"));
        });
    }

    private void seedJobGrades(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO job_grade (id, name, sort_order)
                VALUES (?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            String id = requireText(row, "id");
            ps.setString(1, id);
            ps.setString(2, requireText(row, "job_grade"));
            ps.setInt(3, deriveJobGradeOrder(id));
        });
    }

    private void seedSkillsets(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO skillset (id, job_id, name, skillset_scope)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "job_id"));
            ps.setString(3, requireText(row, "skillset"));
            ps.setString(4, optionalText(row, "skillset_scope"));
        });
    }

    private void seedTeams(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO team (id, name, from_year, to_year)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "team"));
            Integer fromYear = optionalInt(row, "from_year");
            if (fromYear == null) {
                ps.setNull(3, Types.SMALLINT);
            } else {
                ps.setShort(3, fromYear.shortValue());
            }
            Integer toYear = optionalInt(row, "to_year");
            if (toYear == null) {
                ps.setNull(4, Types.SMALLINT);
            } else {
                ps.setShort(4, toYear.shortValue());
            }
        });
    }

    private void seedTechCategories(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO tech_category (id, category)
                VALUES (?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "category"));
        });
    }

    private int seedTechCategorySkillsets(
            List<Map<String, Object>> techCategories,
            Map<String, String> skillsetIdByName
    ) {
        List<String[]> pairs = new ArrayList<>();
        for (Map<String, Object> row : techCategories) {
            String techCategoryId = requireText(row, "id");
            Object rawSkillsets = row.get("skillsets");
            if (rawSkillsets instanceof List<?> list) {
                for (Object item : list) {
                    if (item == null) {
                        continue;
                    }
                    String skillsetName = item.toString();
                    String skillsetId = skillsetIdByName.get(skillsetName);
                    if (skillsetId == null) {
                        throw new IllegalStateException(
                                "tech_category(" + techCategoryId + ")가 알 수 없는 skillset을 참조합니다: " + skillsetName
                        );
                    }
                    pairs.add(new String[]{techCategoryId, skillsetId});
                }
            }
        }
        String sql = """
                INSERT INTO tech_category_skillset (tech_category_id, skillset_id)
                VALUES (?, ?)
                ON CONFLICT (tech_category_id, skillset_id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, pairs, BATCH_SIZE, (ps, pair) -> {
            ps.setString(1, pair[0]);
            ps.setString(2, pair[1]);
        });
        return pairs.size();
    }

    private void seedMemberSkills(
            List<Map<String, Object>> rows,
            Map<String, String> techCategoryIdByName
    ) {
        String sql = """
                INSERT INTO member_skill_catalog (id, skill_name, tech_category_id)
                VALUES (?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            String id = requireText(row, "id");
            String skillName = requireText(row, "skill");
            String categoryName = requireText(row, "category");
            String techCategoryId = techCategoryIdByName.get(categoryName);
            if (techCategoryId == null) {
                throw new IllegalStateException(
                        "member_skill(" + id + ")가 알 수 없는 tech_category를 참조합니다: " + categoryName
                );
            }
            ps.setString(1, id);
            ps.setString(2, skillName);
            ps.setString(3, techCategoryId);
        });
    }

    private void seedCertifications(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO certification_master (id, name, cert_type, issuer)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "id"));
            ps.setString(2, requireText(row, "name"));
            ps.setString(3, requireText(row, "cert_type"));
            ps.setString(4, requireText(row, "issuer"));
        });
    }

    private void seedProjectDomains(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO project_domain (project_id, domain_id, source, decision_id, source_file_id, is_active)
                VALUES (?, ?, 'SEED', NULL, NULL, TRUE)
                ON CONFLICT (project_id, domain_id, COALESCE(decision_id, '')) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "project_id"));
            ps.setString(2, requireText(row, "domain_id"));
        });
    }

    private void seedProjectClients(List<Map<String, Object>> rows) {
        String sql = """
                INSERT INTO project_client (
                    project_id, client_id, relationship_kind, source, decision_id, source_file_id, is_active
                )
                VALUES (?, ?, 'FINAL_CUSTOMER', 'SEED', NULL, NULL, TRUE)
                ON CONFLICT (project_id, client_id, relationship_kind, COALESCE(decision_id, '')) DO NOTHING
                """;
        jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (ps, row) -> {
            ps.setString(1, requireText(row, "project_id"));
            ps.setString(2, requireText(row, "client_id"));
        });
    }

    private static List<Map<String, Object>> requireSection(
            Map<String, List<Map<String, Object>>> yaml,
            String section
    ) {
        List<Map<String, Object>> rows = yaml.get(section);
        if (rows == null) {
            throw new IllegalStateException("standard.yml에 필수 섹션이 없습니다: " + section);
        }
        return rows;
    }

    private static String requireText(Map<String, Object> row, String key) {
        String value = optionalText(row, key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("standard.yml 필수 필드가 비어 있습니다: " + key + " in " + row);
        }
        return value;
    }

    private static String optionalText(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? null : value.toString();
    }

    private static int requireInt(Map<String, Object> row, String key) {
        Integer value = optionalInt(row, key);
        if (value == null) {
            throw new IllegalStateException("standard.yml 필수 정수 필드가 비어 있습니다: " + key + " in " + row);
        }
        return value;
    }

    private static Integer optionalInt(Map<String, Object> row, String key) {
        Object value = row.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(value.toString().trim());
    }

    private static int deriveJobGradeOrder(String id) {
        if (id.length() != 2 || id.charAt(0) != 'G' || id.charAt(1) < '1' || id.charAt(1) > '5') {
            throw new IllegalStateException("지원하지 않는 job_grade ID 형식입니다: " + id);
        }
        return id.charAt(1) - '0';
    }

    public record SeedSummary(
            int clients,
            int projects,
            int domains,
            int roles,
            int skills,
            int jobs,
            int jobGrades,
            int skillsets,
            int teams,
            int techCategories,
            int techCategorySkillsets,
            int memberSkills,
            int certifications,
            int projectDomains,
            int projectClients
    ) {
    }
}
