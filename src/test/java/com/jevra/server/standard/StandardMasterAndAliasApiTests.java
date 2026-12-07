package com.jevra.server.standard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StandardMasterAndAliasApiTests {

    private static final String EXPORT_TOKEN = "test-standards-export-token";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StandardSeedLoader seedLoader;

    @Autowired
    StandardEntityValidator validator;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    private String bearerFor(Role role) {
        User user = new User(100L + role.ordinal(), role.name().toLowerCase() + "@sk.com", "hash", role.name(), role, null);
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    @Test
    void standard_yml_14개_섹션이_멱등_적재되고_기존_보강값을_덮어쓰지_않는다() {
        assertThat(count("client")).isGreaterThanOrEqualTo(80);
        assertThat(count("project")).isGreaterThanOrEqualTo(2560);
        assertThat(count("domain")).isGreaterThanOrEqualTo(10);
        assertThat(count("role")).isGreaterThanOrEqualTo(23);
        assertThat(count("skill")).isGreaterThanOrEqualTo(530);
        assertThat(count("job")).isGreaterThanOrEqualTo(8);
        assertThat(count("job_grade")).isEqualTo(5);
        assertThat(count("skillset")).isGreaterThanOrEqualTo(25);
        assertThat(count("team")).isGreaterThanOrEqualTo(203);
        assertThat(count("tech_category")).isGreaterThanOrEqualTo(55);
        assertThat(count("tech_category_skillset")).isGreaterThan(0);
        assertThat(count("member_skill_catalog")).isGreaterThanOrEqualTo(162);
        assertThat(count("certification_master")).isGreaterThanOrEqualTo(103);
        assertThat(count("project_domain")).isGreaterThanOrEqualTo(2560);
        assertThat(count("project_client")).isGreaterThanOrEqualTo(2560);

        // job_grade.sort_order 파생 검증 (G1=1 .. G5=5)
        List<Integer> orders = jdbcTemplate.queryForList(
                "SELECT sort_order FROM job_grade ORDER BY id ASC",
                Integer.class
        );
        assertThat(orders).containsExactly(1, 2, 3, 4, 5);

        // 운영 보강값(skill.korean_names)을 넣은 뒤 Seed를 재실행해도 덮어쓰지 않고 건수도 동일하다.
        jdbcTemplate.update("UPDATE skill SET korean_names = '[\"자바\"]'::jsonb WHERE id = 'S001'");
        int beforeProjects = count("project");
        int beforeProjectClients = count("project_client");
        int beforeProjectDomains = count("project_domain");

        seedLoader.loadConfiguredSeed();

        assertThat(count("project")).isEqualTo(beforeProjects);
        assertThat(count("project_client")).isEqualTo(beforeProjectClients);
        assertThat(count("project_domain")).isEqualTo(beforeProjectDomains);
        String koreanNames = jdbcTemplate.queryForObject(
                "SELECT korean_names::text FROM skill WHERE id = 'S001'",
                String.class
        );
        assertThat(koreanNames).contains("자바");
    }

    @Test
    void 다형적_표준_엔티티_실존_검증기가_11종_모두를_판별한다() {
        assertThat(validator.exists(StandardEntityType.CLIENT, "C01")).isTrue();
        assertThat(validator.exists(StandardEntityType.PROJECT, "P0001")).isTrue();
        assertThat(validator.exists(StandardEntityType.ROLE, "R01")).isTrue();
        assertThat(validator.exists(StandardEntityType.SKILL, "S001")).isTrue();
        assertThat(validator.exists(StandardEntityType.CERTIFICATION, "CE001")).isTrue();
        assertThat(validator.exists(StandardEntityType.TEAM, "T001")).isTrue();
        assertThat(validator.exists(StandardEntityType.DOMAIN, "D01")).isTrue();
        assertThat(validator.exists(StandardEntityType.JOB, "J01")).isTrue();
        assertThat(validator.exists(StandardEntityType.JOB_GRADE, "G1")).isTrue();
        assertThat(validator.exists(StandardEntityType.SKILLSET, "SS01")).isTrue();
        assertThat(validator.exists(StandardEntityType.MEMBER_SKILL, "MS001")).isTrue();

        assertThat(validator.exists(StandardEntityType.CLIENT, "C99999")).isFalse();
        assertThat(validator.exists(StandardEntityType.SKILLSET, "INVALID")).isFalse();
    }

    @Test
    void API_009_010_표준_검색과_상세조회에서_JOB정의와_SKILLSET속성을_반환한다() throws Exception {
        String employeeToken = bearerFor(Role.EMPLOYEE);

        // JOB: jobDefinition 포함 확인 (#63 코멘트 요구사항)
        int expectedJobs = count("job");
        assertThat(expectedJobs).isGreaterThanOrEqualTo(8);
        mockMvc.perform(get("/api/v1/standard-entities")
                        .param("type", "JOB")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(expectedJobs))
                .andExpect(jsonPath("$.items[0].type").value("JOB"))
                .andExpect(jsonPath("$.items[0].standardId").value("J01"))
                .andExpect(jsonPath("$.items[0].attributes.jobDefinition").isNotEmpty())
                .andExpect(jsonPath("$.items[0].activeAliasCount").isNumber());

        // PROJECT: 명세 attributes.year·businessType
        mockMvc.perform(get("/api/v1/standard-entities/PROJECT/P0001")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attributes.year").isNumber())
                .andExpect(jsonPath("$.attributes.businessType").isNotEmpty());

        // SKILLSET: jobId, skillsetScope 포함 확인 (#63 코멘트 요구사항)
        mockMvc.perform(get("/api/v1/standard-entities")
                        .param("type", "SKILLSET")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].standardId").value("SS01"))
                .andExpect(jsonPath("$.items[0].attributes.jobId").isNotEmpty())
                .andExpect(jsonPath("$.items[0].attributes.skillsetScope").isNotEmpty());

        // 단건 상세 조회
        mockMvc.perform(get("/api/v1/standard-entities/MEMBER_SKILL/MS001")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("MEMBER_SKILL"))
                .andExpect(jsonPath("$.standardId").value("MS001"))
                .andExpect(jsonPath("$.attributes.techCategoryId").isNotEmpty())
                .andExpect(jsonPath("$.attributes.category").isNotEmpty())
                .andExpect(jsonPath("$.activeAliasCount").isNumber());

        // 잘못된 유형(400), 잘못된 ID 형식(400), 없는 ID(404)
        mockMvc.perform(get("/api/v1/standard-entities")
                        .param("type", "UNKNOWN")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ENTITY_TYPE"));

        mockMvc.perform(get("/api/v1/standard-entities/CLIENT/NOT_A_CODE")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_STANDARD_ID"));

        mockMvc.perform(get("/api/v1/standard-entities/CLIENT/C9999")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_NOT_FOUND"));
    }

    @Test
    void API_011_HR만_신규_표준_엔티티를_등록하고_catalogVersion이_증가한다() throws Exception {
        String hrToken = bearerFor(Role.HR);
        String pmToken = bearerFor(Role.PM);

        String skillBody = """
                {
                  "type": "SKILL",
                  "name": "JevTestFramework-%s",
                  "attributes": {
                    "kind": "프레임워크",
                    "koreanNames": ["제브테스트프레임워크"]
                  }
                }
                """.formatted(UUID.randomUUID().toString().substring(0, 8));

        // PM은 403 거부
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, pmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(skillBody))
                .andExpect(status().isForbidden());

        // HR은 201 등록 + 새 standardId / catalogVersion 반환
        MvcResult skillResult = mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(skillBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SKILL"))
                .andExpect(jsonPath("$.standardId").isNotEmpty())
                .andExpect(jsonPath("$.attributes.kind").value("프레임워크"))
                .andExpect(jsonPath("$.attributes.koreanNames[0]").value("제브테스트프레임워크"))
                .andExpect(jsonPath("$.catalogVersion").isNotEmpty())
                .andReturn();

        String newSkillId = JsonPath.read(skillResult.getResponse().getContentAsString(), "$.standardId");
        assertThat(newSkillId).matches("^S[0-9]{3,}$");

        // 같은 표준명(대소문자·앞뒤 공백 무시) 재등록은 409
        String existingClientName = jdbcTemplate.queryForObject("SELECT name FROM client WHERE id = 'C01'", String.class);
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "CLIENT", "name": " %s " }
                                """.formatted(existingClientName.toLowerCase())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_DUPLICATE"))
                .andExpect(jsonPath("$.existingStandardId").value("C01"))
                .andExpect(jsonPath("$.existingName").value(existingClientName));

        // 등록된 한글명으로 API-009 검색 가능
        mockMvc.perform(get("/api/v1/standard-entities")
                        .param("type", "SKILL")
                        .param("q", "제브테스트프레임워크")
                        .header(HttpHeaders.AUTHORIZATION, pmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].standardId").value(newSkillId));

        // PROJECT 등록 검증
        String projectBody = """
                {
                  "type": "PROJECT",
                  "name": "새봄저축은행 2026년 코어뱅킹 고도화",
                  "attributes": {
                    "programKey": "SAEBOM_CORE",
                    "businessType": "고도화",
                    "stage": "1차",
                    "year": 2026,
                    "contractStartMonth": "2026-01",
                    "contractEndMonth": "2026-12",
                    "isInternal": false
                  }
                }
                """;
        MvcResult projectResult = mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(projectBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("PROJECT"))
                .andExpect(jsonPath("$.attributes.year").value(2026))
                .andExpect(jsonPath("$.attributes.contractStartMonth").value("2026-01"))
                .andExpect(jsonPath("$.attributes.contractEndMonth").value("2026-12"))
                .andReturn();
        String newProjectId = JsonPath.read(projectResult.getResponse().getContentAsString(), "$.standardId");
        assertThat(newProjectId).matches("^P[0-9]{4,}$");

        // 필수 속성 누락 시 400
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "type": "PROJECT",
                                  "name": "잘못된 프로젝트",
                                  "attributes": { "businessType": "잘못된값" }
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_BUSINESS_TYPE"));
    }

    @Test
    void API_012_014_별칭_추가_조회_중복거부_비활성화_및_재등록이_동작한다() throws Exception {
        String hrToken = bearerFor(Role.HR);
        String employeeToken = bearerFor(Role.EMPLOYEE);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String aliasText = "인프라SA-" + suffix;

        // 일반 구성원은 403 거부
        mockMvc.perform(get("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isForbidden());

        // decisionId는 필수 (Notion API-013)
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "aliasText": "%s" }
                                """.formatted(aliasText)))
                .andExpect(status().isBadRequest());

        // 존재하지 않는 표준 ID에 별칭 추가 시 404
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R999/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBody(aliasText, suffix)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_NOT_FOUND"));

        // 비교할 글자가 없는 별칭은 400
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBody("(-_-)", suffix)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ALIAS_TEXT"));

        // HR 확정 판정 시드 (V6 decision_log FK + API-013 422 검증 연계)
        String confirmedRoleDecisionId = seedDecision("DEC-" + suffix, "ROLE", "R05", "HR_CONFIRMED");
        String confirmedRoleDecisionId2 = seedDecision("DEC-" + suffix + "-2", "ROLE", "R05", "HR_CONFIRMED");
        String reviewOnlyDecisionId = seedDecision("DEC-REV-" + suffix, "ROLE", "R05", "REVIEW_REQUIRED");
        String otherEntityDecisionId = seedDecision("DEC-OTH-" + suffix, "SKILL", "S001", "HR_CONFIRMED");

        // decisionId가 없거나(미존재), HR_CONFIRMED가 아니거나, 다른 표준 엔티티 판정이면 422 CLIENT_INVALID_REFERENCE
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(aliasText, "DEC-MISSING-" + suffix)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("CLIENT_INVALID_REFERENCE"));

        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(aliasText, reviewOnlyDecisionId)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("CLIENT_INVALID_REFERENCE"));

        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(aliasText, otherEntityDecisionId)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("CLIENT_INVALID_REFERENCE"));

        // HR 별칭 추가 -> HR_CONFIRMED, 응답은 명세대로 aliasId
        MvcResult created = mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(aliasText, confirmedRoleDecisionId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.aliasId").isNotEmpty())
                .andExpect(jsonPath("$.aliasText").value(aliasText))
                .andExpect(jsonPath("$.entityType").value("ROLE"))
                .andExpect(jsonPath("$.standardId").value("R05"))
                .andExpect(jsonPath("$.source").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.isActive").value(true))
                .andExpect(jsonPath("$.catalogVersion").isNotEmpty())
                .andReturn();
        String aliasId = JsonPath.read(created.getResponse().getContentAsString(), "$.aliasId");

        // 표기만 다르고 비교용 키가 같으면 409 (대소문자·공백·하이픈 무시)
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(" 인프라 sa " + suffix.toUpperCase(), confirmedRoleDecisionId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALIAS_ALREADY_EXISTS"));

        // 별칭으로도 API-009 검색 가능, activeAliasCount 반영
        mockMvc.perform(get("/api/v1/standard-entities")
                        .param("type", "ROLE")
                        .param("q", aliasText)
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].standardId").value("R05"))
                .andExpect(jsonPath("$.items[0].activeAliasCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        // 목록 조회에 노출 (기본 activeOnly=true)
        MvcResult activeListResult = mockMvc.perform(get("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andReturn();
        List<Boolean> activeFlags = JsonPath.read(
                activeListResult.getResponse().getContentAsString(),
                "$.items[?(@.aliasId == '" + aliasId + "')].isActive"
        );
        assertThat(activeFlags).containsExactly(true);

        // DELETE 비활성화 -> 204, 행은 보존되고 is_active=false + deactivated_at 설정
        mockMvc.perform(delete("/api/v1/aliases/" + aliasId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        Boolean activeInDb = jdbcTemplate.queryForObject(
                "SELECT is_active FROM entity_alias WHERE id = ?",
                Boolean.class,
                aliasId
        );
        Object deactivatedAt = jdbcTemplate.queryForObject(
                "SELECT deactivated_at FROM entity_alias WHERE id = ?",
                Object.class,
                aliasId
        );
        assertThat(activeInDb).isFalse();
        assertThat(deactivatedAt).isNotNull();

        // 기본 조회에서는 제외, activeOnly=false에서는 포함
        mockMvc.perform(get("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.aliasId == '" + aliasId + "')]").isEmpty());

        MvcResult allListResult = mockMvc.perform(get("/api/v1/standard-entities/ROLE/R05/aliases")
                        .param("activeOnly", "false")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andReturn();
        List<Boolean> inactiveFlags = JsonPath.read(
                allListResult.getResponse().getContentAsString(),
                "$.items[?(@.aliasId == '" + aliasId + "')].isActive"
        );
        assertThat(inactiveFlags).containsExactly(false);

        // 비활성화 이후 같은 키를 다시 등록할 수 있다
        mockMvc.perform(post("/api/v1/standard-entities/ROLE/R05/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision(aliasText, confirmedRoleDecisionId2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.source").value("HR_CONFIRMED"))
                .andExpect(jsonPath("$.isActive").value(true));
    }

    @Test
    void API_013_비교용_키는_AI_make_key와_같아서_C플플과_C샵이_충돌하지_않는다() throws Exception {
        String hrToken = bearerFor(Role.HR);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String skillDecisionId = seedDecision("DEC-SK-" + suffix, "SKILL", "S001", "HR_CONFIRMED");

        for (String text : List.of("C++" + suffix, "C#" + suffix)) {
            mockMvc.perform(post("/api/v1/standard-entities/SKILL/S001/aliases")
                            .header(HttpHeaders.AUTHORIZATION, hrToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(aliasBodyWithDecision(text, skillDecisionId)))
                    .andExpect(status().isCreated());
        }

        List<String> keys = jdbcTemplate.queryForList(
                "SELECT lookup_key FROM entity_alias WHERE standard_id = 'S001' AND alias_text IN (?, ?)",
                String.class,
                "C++" + suffix,
                "C#" + suffix
        );
        assertThat(keys).containsExactlyInAnyOrder("c#" + suffix, "c++" + suffix);
    }

    @Test
    void API_049_내부_내보내기가_정적_토큰을_검증하고_AI_from_erd_계약과_일치하는_응답을_반환한다() throws Exception {
        String hrToken = bearerFor(Role.HR);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String certDecisionId = seedDecision("DEC-CERT-" + suffix, "CERTIFICATION", "CE001", "HR_CONFIRMED");
        String clientDecisionId = seedDecision("DEC-AI-" + suffix, "CLIENT", "C01", "HR_CONFIRMED");

        // 자격증 별칭(CERTIFICATION -> AI wire CERT_NAME 매핑 검증용) 생성 후 비활성화 + 재등록
        MvcResult certAlias = mockMvc.perform(post("/api/v1/standard-entities/CERTIFICATION/CE001/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision("자격증별칭-" + suffix, certDecisionId)))
                .andExpect(status().isCreated())
                .andReturn();
        String inactiveAliasId = JsonPath.read(certAlias.getResponse().getContentAsString(), "$.aliasId");

        mockMvc.perform(delete("/api/v1/aliases/" + inactiveAliasId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        MvcResult reactivatedAlias = mockMvc.perform(post("/api/v1/standard-entities/CERTIFICATION/CE001/aliases")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision("자격증별칭-" + suffix, certDecisionId)))
                .andExpect(status().isCreated())
                .andReturn();
        String activeAliasId = JsonPath.read(reactivatedAlias.getResponse().getContentAsString(), "$.aliasId");

        String aiKeyAliasId = "AL-AI-" + suffix;
        jdbcTemplate.update("""
                INSERT INTO entity_alias (id, entity_type, standard_id, alias_text, lookup_key, context_key, source, decision_id)
                VALUES (?, 'CLIENT', 'C01', ?, ?, '', 'HR_CONFIRMED', ?)
                """, aiKeyAliasId, "주식회사 에이아이키" + suffix, "에이아이키" + suffix, clientDecisionId);

        // 인증 헤더 없음 / 틀린 토큰 -> 401
        mockMvc.perform(get("/internal/api/v1/standards/export"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_STANDARDS_TOKEN"));

        mockMvc.perform(get("/internal/api/v1/standards/export")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_STANDARDS_TOKEN"));

        // 올바른 정적 Bearer 토큰 -> 200 OK (JWT 디코더를 거치지 않음)
        MvcResult exported = mockMvc.perform(get("/internal/api/v1/standards/export")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + EXPORT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").isNotEmpty())
                .andExpect(jsonPath("$.standard.client[0].id").value("C01"))
                .andExpect(jsonPath("$.standard.client[0].name").isNotEmpty())
                .andExpect(jsonPath("$.standard.project[0].contract_start_month").isNotEmpty())
                .andExpect(jsonPath("$.standard.project_domain[0].project_id").isNotEmpty())
                .andExpect(jsonPath("$.standard.project_client[0].client_id").isNotEmpty())
                .andExpect(jsonPath("$.standard.skill[0].korean_names").isArray())
                .andExpect(jsonPath("$.standard.tech_category[0].skillsets").isArray())
                .andExpect(jsonPath("$.standard.member_skill_catalog[0].skill_name").isNotEmpty())
                .andExpect(jsonPath("$.standard.member_skill_catalog[0].tech_category_id").isNotEmpty())
                .andExpect(jsonPath("$.standard.certification_master[0].id").value("CE001"))
                .andReturn();

        String body = exported.getResponse().getContentAsString();
        List<Map<String, Object>> aliases = JsonPath.read(body, "$.standard.entity_alias");

        int inactiveIndex = -1;
        int activeIndex = -1;
        for (int i = 0; i < aliases.size(); i++) {
            Map<String, Object> row = aliases.get(i);
            if (inactiveAliasId.equals(row.get("id"))) {
                inactiveIndex = i;
                assertThat(row.get("entity_type")).isEqualTo("CERT_NAME");
                assertThat(row.get("is_active")).isEqualTo(false);
            }
            if (activeAliasId.equals(row.get("id"))) {
                activeIndex = i;
                assertThat(row.get("entity_type")).isEqualTo("CERT_NAME");
                assertThat(row.get("is_active")).isEqualTo(true);
            }
        }
        assertThat(inactiveIndex).isGreaterThanOrEqualTo(0);
        assertThat(activeIndex).isGreaterThan(inactiveIndex);

        // BE가 alias_text로 만든 키는 비워 보내고(AI가 유형별 규칙으로 다시 만듦), AI가 준 키는 그대로 보낸다 (API-049)
        Map<String, Object> beKeyRow = aliases.get(activeIndex);
        assertThat(beKeyRow).containsKey("lookup_key");
        assertThat(beKeyRow.get("lookup_key")).isNull();
        Map<String, Object> aiKeyRow = aliases.stream()
                .filter(row -> aiKeyAliasId.equals(row.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(aiKeyRow.get("lookup_key")).isEqualTo("에이아이키" + suffix);
    }

    @Test
    void API_011_makeKey_기반_표준명과_활성별칭_중복을_막고_기존표준정보를_반환한다() throws Exception {
        String hrToken = bearerFor(Role.HR);
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String canonicalName = "새봄저축은행" + tag;

        MvcResult created = mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "CLIENT", "name": "%s" }
                                """.formatted(canonicalName)))
                .andExpect(status().isCreated())
                .andReturn();
        String clientId = JsonPath.read(created.getResponse().getContentAsString(), "$.standardId");

        // 띄어쓰기·대소문자·기호만 다른 표준명 → 409 + existingStandardId/existingName
        for (String variant : List.of(
                "새봄 저축은행 " + tag.toUpperCase(),
                "(새봄)-저축은행_" + tag
        )) {
            mockMvc.perform(post("/api/v1/standard-entities")
                            .header(HttpHeaders.AUTHORIZATION, hrToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    { "type": "CLIENT", "name": "%s" }
                                    """.formatted(variant)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_DUPLICATE"))
                    .andExpect(jsonPath("$.existingStandardId").value(clientId))
                    .andExpect(jsonPath("$.existingName").value(canonicalName));
        }

        // 활성 별칭과 겹치면 409 + 대상 표준의 existingStandardId/existingName
        String decisionId = seedDecision("DEC-DUP-" + tag, "CLIENT", clientId, "HR_CONFIRMED");
        MvcResult aliasCreated = mockMvc.perform(post("/api/v1/standard-entities/CLIENT/{id}/aliases", clientId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(aliasBodyWithDecision("SB약칭-" + tag, decisionId)))
                .andExpect(status().isCreated())
                .andReturn();
        String aliasId = JsonPath.read(aliasCreated.getResponse().getContentAsString(), "$.aliasId");

        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "CLIENT", "name": "sb 약칭 %s" }
                                """.formatted(tag.toUpperCase())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_DUPLICATE"))
                .andExpect(jsonPath("$.existingStandardId").value(clientId))
                .andExpect(jsonPath("$.existingName").value(canonicalName));

        // 다른 유형(DOMAIN)은 같은 이름이어도 등록 허용
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "DOMAIN", "name": "%s" }
                                """.formatted(canonicalName)))
                .andExpect(status().isCreated());

        // 별칭 비활성화 후에는 같은 이름으로 신규 등록 가능
        mockMvc.perform(delete("/api/v1/aliases/{aliasId}", aliasId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "CLIENT", "name": "SB약칭 %s" }
                                """.formatted(tag)))
                .andExpect(status().isCreated());

        // PROJECT는 동명 등록 허용 유지
        String projectBody = """
                {
                  "type": "PROJECT",
                  "name": "동명프로젝트-%s",
                  "attributes": {
                    "businessType": "구축",
                    "year": 2026,
                    "contractStartMonth": "2026-01"
                  }
                }
                """.formatted(tag);
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(projectBody))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(projectBody))
                .andExpect(status().isCreated());

        // MEMBER_SKILL은 (이름, 기술 분류) 묶음 기준 중복 검사 유지
        List<String> techCategoryIds = jdbcTemplate.queryForList(
                "SELECT id FROM tech_category ORDER BY id ASC LIMIT 2",
                String.class
        );
        String msName = "보유기술테스트-" + tag;
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "MEMBER_SKILL", "name": "%s", "attributes": { "techCategoryId": "%s" } }
                                """.formatted(msName, techCategoryIds.get(0))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "MEMBER_SKILL", "name": "%s", "attributes": { "techCategoryId": "%s" } }
                                """.formatted(msName, techCategoryIds.get(0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STANDARD_ENTITY_DUPLICATE"));
        mockMvc.perform(post("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "type": "MEMBER_SKILL", "name": "%s", "attributes": { "techCategoryId": "%s" } }
                                """.formatted(msName, techCategoryIds.get(1))))
                .andExpect(status().isCreated());
    }

    private String seedDecision(String decisionId, String entityType, String standardId, String status) {
        String key = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String empId = "EMP_STD_" + key;
        String fileId = "file-std-" + key;
        String jobId = "job-std-" + key;
        String rowId = fileId + ":1";

        jdbcTemplate.update("""
                INSERT INTO users (email, password_hash, name, role)
                VALUES ('hr-seed@sk.com', 'hash', 'HR Seed', 'HR')
                ON CONFLICT (email) DO NOTHING
                """);
        Long hrUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM users WHERE email = 'hr-seed@sk.com'",
                Long.class
        );
        Long actorUserId = "HR_CONFIRMED".equals(status) ? hrUserId : null;
        String method = "HR_CONFIRMED".equals(status) ? "HR" : "JEV";

        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", empId, empId);
        jdbcTemplate.update("""
                INSERT INTO profile_file (id, employee_id, input_kind, file_name, storage_path, sha256, version, status, is_active, uploaded_by)
                VALUES (?, ?, 'MARKDOWN', 'seed.md', ?, ?, 1, 'REVIEW_REQUIRED', FALSE, ?)
                """, fileId, empId, "profiles/" + empId + "/" + fileId + ".md", key + key + key + key + "0000000000000000", hrUserId);
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, 'SUCCEEDED', 'NOT_REQUESTED', NOW() + INTERVAL '15 minutes')
                """, jobId, fileId);
        jdbcTemplate.update("""
                INSERT INTO source_row (id, file_id, employee_id, line, section, cells)
                VALUES (?, ?, ?, 1, 'project', '{}'::jsonb)
                """, rowId, fileId, empId);
        jdbcTemplate.update("""
                INSERT INTO decision_log (
                    id, job_id, source_row_id, mention_id, source_field, fragment_index,
                    raw_text, entity_type, standard_id, status, method, actor_user_id, is_latest
                )
                VALUES (?, ?, ?, ?, 'role', 0, 'seed-raw', ?, ?, ?, ?, ?, TRUE)
                """, decisionId, jobId, rowId, rowId + ":role:0", entityType, standardId, status, method, actorUserId);
        return decisionId;
    }

    private static String aliasBody(String aliasText, String decisionSuffix) {
        return aliasBodyWithDecision(aliasText, "DEC-" + decisionSuffix);
    }

    private static String aliasBodyWithDecision(String aliasText, String decisionId) {
        return """
                { "aliasText": "%s", "decisionId": "%s" }
                """.formatted(aliasText, decisionId);
    }

    private int count(String table) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }
}
