package com.jevra.server.graph;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import jakarta.servlet.Filter;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpHeaders;
import com.jevra.server.service.GraphSearchCall;
import com.jevra.server.service.GraphSearchService;
import com.jevra.server.service.Viewer;
import jakarta.validation.Validator;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** 적재한 데이터가 조회 API에서 올바르게 나오는지 실제 Neo4j로 확인한다. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, GraphSyncServiceTests.Neo4jConfig.class})
class GraphQueryTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);

    @Autowired
    GraphSyncService sync;

    @Autowired
    Neo4jClient neo4j;

    @Autowired
    WebApplicationContext context;

    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer tokens;

    @Autowired
    GraphSearchService searchService;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    Validator validator;

    /** 토큰을 읽어 로그인 사용자를 정하는 실제 보안 필터 */
    @Autowired
    @Qualifier("springSecurityFilterChain")
    Filter securityFilter;

    @BeforeEach
    void setUp() {
        // 조회 범위는 AccessScopeMatrixTests에서 확인한다. 여기서는 전사를 보는 HR로 조회한다.
        String token = tokens.issue(new User(1L, "hr@sk.com", null, "HR", Role.HR, null));
        mockMvc = MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter)
                .defaultRequest(get("/").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .build();
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @Test
    void employeeDetailReturnsEverythingAndMergesSameNames() throws Exception {
        var participations = new ArrayList<Participation>();
        var skills = new ArrayList<SkillLink>();
        for (int i = 0; i < 60; i++) {
            participations.add(participation("P" + (1000 + i), "V001:" + i, "2026-01-01", "2026-02-01", false));
            skills.add(skill("S" + (100 + i), "기술" + i, SkillOrigin.PROJECT));
        }
        skills.add(skill("S500", "JavaScript", SkillOrigin.PROJECT));
        skills.add(skill("MS107", "javascript", SkillOrigin.PROFILE));
        skills.add(skill("MS108", "JavaScript", SkillOrigin.PROFILE));
        load("V001", participations, skills);

        search("""
                {"type": "query", "intent": "employee_detail", "target": {"employeeId": "V001"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].projects", hasSize(60)))
                .andExpect(jsonPath("$.results[0].skills", hasSize(61)))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)]", hasSize(1)))
                // 보유기술 표(MS###)보다 표준 기술(S###)의 표기를 쓴다.
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].name", is(List.of("JavaScript"))))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].skillIds[*]",
                        containsInAnyOrder("S500", "MS107", "MS108")))
                .andExpect(jsonPath("$.results[0].skills[?(@.name =~ /javascript/i)].origins[*]",
                        containsInAnyOrder("PROJECT", "PROFILE")))
                // 검색 그래프는 찾은 노드만 보여준다. 펼치기는 이웃 확장 API가 한다.
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("EMPLOYEE:V001"))));
    }

    @Test
    void employeeDetailTellsOngoingFromUnknownEnd() throws Exception {
        load("V001", List.of(
                participation("P1001", "V001:1", "2025-01-01", null, true),
                participation("P1002", "V001:2", "2025-01-01", null, false)), List.of());

        search("""
                {"type": "query", "intent": "employee_detail", "target": {"employeeId": "V001"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].projects[*].projectId", is(List.of("P1001", "P1002"))))
                .andExpect(jsonPath("$.results[0].projects[*].ongoing", is(List.of(true, false))));
    }

    @Test
    void employeeSearchPutsUnknownCareerLast() throws Exception {
        var participations = List.of(participation("P1001", "a", "2026-01-01", "2026-02-01", false));
        sync.sync(new CareerGraph(new Employee("V001", "V001", null), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V002", "V002", 3.0), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V003", "V003", 10.0), participations, List.of()), LOAD_DATE);

        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1001"]}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V003", "V002", "V001"))));
    }

    @Test
    void periodSearchExcludesUnknownDatesAndKeepsOngoing() throws Exception {
        load("V001", participation("P1001", "a", "2026-02-01", "2026-04-30", false));
        load("V002", participation("P1001", "b", null, null, false));
        load("V003", participation("P1001", "c", "2025-01-01", null, true));
        load("V004", participation("P1001", "d", "2025-01-01", "2025-12-31", false));
        load("V005", participation("P1001", "e", "2026-06-01", "2026-12-31", false));
        load("V006", participation("P1001", "f", "2025-01-01", null, false));

        assertPeriod("\"from\": \"2026-03\", \"to\": \"2026-03\"", "V001", "V003");
        assertPeriod("\"from\": \"2026-03\"", "V001", "V003", "V005");
        assertPeriod("\"to\": \"2025-12\"", "V003", "V004", "V006");
        // 종료일을 몰라도 기간 시작 이후에 시작했으면 기간과 겹친다.
        assertPeriod("\"from\": \"2024-06\"", "V001", "V003", "V004", "V005", "V006");
        assertPeriod("\"from\": \"2025-01\", \"to\": \"2025-01\"", "V003", "V004", "V006");
        // 기간을 묻지 않으면 날짜 없는 참여도 찾는다.
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1001"]}}""")
                .andExpect(jsonPath("$.results", hasSize(6)));
    }

    @Test
    void acceptsAiQueriesAsTheyAre() throws Exception {
        load("V001", participation("P0001", "a", "2024-01-01", "2024-12-31", false));
        // JevRA-AI docs/chatbot_query.md, chatbot_rank.md의 예시와 목적별 질문
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"skillIds": ["S001"],
                  "memberSkillIds": ["MS132", "MS160"], "minCareerYears": 5, "careerScope": "total"}, "target": {},
                 "resolved": [
                  {"text": "자바", "field": "skillIds", "standardIds": ["S001"], "status": "linked", "confidence": 1.0, "suggestions": [], "hrReason": null},
                  {"text": "EugTech", "field": "clientIds", "standardIds": [], "status": "unresolved", "confidence": 0.57,
                   "suggestions": [{"standardId": "C25", "name": "유진테크", "probability": 0.57}], "hrReason": "LOW_CONFIDENCE"},
                  {"text": "홍길동", "field": "employeeName", "standardIds": [], "status": "name"}],
                 "limit": 20}""").andExpect(status().isOk()).andExpect(jsonPath("$.status", is("OK")));
        for (String query : List.of(
                "\"intent\": \"employee_search\", \"filters\": {}, \"target\": {\"employeeName\": \"홍길동\"}",
                "\"intent\": \"employee_search\", \"filters\": {}, \"target\": {}",
                "\"intent\": \"similar_experience\", \"filters\": {}, \"target\": {\"similarToProjectId\": \"P0322\"}",
                "\"intent\": \"project_review\", \"filters\": {\"projectIds\": [\"P1903\"], \"roleIds\": [\"R05\"], \"projectStatus\": \"ended\"}, \"target\": {}",
                "\"intent\": \"available_staff\", \"filters\": {\"skillIds\": [\"S001\"], \"clientIds\": [\"C01\"], \"availability\": {\"from\": \"2027-03\", \"to\": \"2027-03\"}}, \"target\": {}")) {
            search("{\"type\": \"query\", " + query + ", \"resolved\": [], \"limit\": 100}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status", is("OK")));
        }
        for (String query : List.of(
                "\"intent\": \"skill_distribution\", \"filters\": {}, \"target\": {}")) {
            search("{\"type\": \"query\", " + query + ", \"resolved\": [], \"limit\": 20}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status", is("PLANNED")))
                    .andExpect(jsonPath("$.results", hasSize(0)));
        }
        // 단기 지원은 로그인한 팀장의 팀원 안에서만 찾는다. 로그인 정보가 없으면 찾지 않는다.
        search("""
                {"type": "query", "intent": "short_term_support", "filters": {}, "target": {}, "limit": 20}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("NO_TEAM")))
                .andExpect(jsonPath("$.results", hasSize(0)));
        search("""
                {"type": "query", "intent": "project_detail", "target": {}}""").andExpect(status().isBadRequest());
    }

    @Test
    void sameSkillInProjectOrProfileCountsAsOneCondition() throws Exception {
        load("V001", List.of(work("P1001", "a", "S001")), List.of(skill("S001", "Java", SkillOrigin.PROJECT)));
        load("V002", List.of(work("P1001", "b", "S009")), List.of(skill("MS132", "JAVA", SkillOrigin.PROFILE)));
        load("V003", List.of(work("P1001", "c", "S009")), List.of(
                skill("S009", "Spring Framework", SkillOrigin.PROJECT), skill("MS160", "java", SkillOrigin.PROFILE)));
        load("V004", List.of(work("P1001", "d", "S009")), List.of(skill("MS200", "Spring", SkillOrigin.PROFILE)));

        assertEmployees("\"skillIds\": [\"S001\"], \"memberSkillIds\": [\"MS132\", \"MS160\"]", "V001", "V002", "V003");
        // 기술이 두 개면 둘 다 있어야 한다. 자바 보유기술이 스프링 조건까지 채우지는 않는다.
        assertEmployees("\"skillIds\": [\"S001\", \"S009\"], \"memberSkillIds\": [\"MS132\", \"MS160\", \"MS200\"]", "V002", "V003");
        assertEmployees("\"memberSkillIds\": [\"MS200\"]", "V004");
    }

    @Test
    void estimatesAvailabilityAndEndedProjectsFromParticipation() throws Exception {
        load("V001", participation("P1001", "a", "2020-01-01", "2021-12-31", false));
        load("V002", participation("P1002", "b", "2020-01-01", null, true));
        load("V003", participation("P1003", "c", "2020-01-01", "2099-12-31", false));
        load("V004", participation("P1004", "d", "2020-01-01", null, false));

        assertEmployees("\"availability\": {\"from\": \"2030-03\", \"to\": \"2030-03\"}", "V001", "V004");
        assertEmployees("\"availability\": {\"from\": \"2021-12\", \"to\": \"2021-12\"}", "V004");
        assertEmployees("\"availability\": {\"from\": \"2100-01\", \"to\": \"2100-01\"}", "V001", "V003", "V004");
        assertEmployees("\"projectStatus\": \"ended\"", "V001");
        assertEmployees("\"projectIds\": [\"P1002\"], \"projectStatus\": \"ended\"");
        assertEmployees("\"projectStatus\": \"ongoing\"", "V002", "V003");

        // 미래 예정 참여는 아직 진행 중이 아니다.
        load("V005", participation("P1005", "e", "2099-01-01", "2099-12-31", false));
        assertEmployees("\"projectStatus\": \"ongoing\"", "V002", "V003");
        search("""
                {"type": "query", "intent": "project_review", "filters": {"projectStatus": "ongoing"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].projectId", containsInAnyOrder("P1002", "P1003")));
    }

    @Test
    void personSkillsMatchesAnySkillInEachGroupAcrossParticipationAndProfile() throws Exception {
        load("V001", List.of(work("P1001", "a", "S010", "S001")),
                List.of(skill("S009", "Spring Framework", SkillOrigin.PROJECT),
                        skill("S010", "Spring Boot", SkillOrigin.PROJECT),
                        skill("S001", "Java", SkillOrigin.PROJECT)));
        load("V002", List.of(work("P1001", "b", "S002")),
                List.of(skill("MS200", "Spring", SkillOrigin.PROFILE),
                        skill("S002", "Kotlin", SkillOrigin.PROJECT)));
        load("V003", List.of(work("P1001", "c", "S009")),
                List.of(skill("S009", "Spring Framework", SkillOrigin.PROJECT)));

        // 묶음1(S009|S010) AND 묶음2(S001|S002): V001(참여 S010+S001), V002(보유 Spring+참여 S002) 통과, V003 제외
        assertEmployees("\"personSkills\": [[\"S009\", \"S010\"], [\"S001\", \"S002\"]]", "V001", "V002");
        assertEmployees("\"personSkills\": [[\"S009\", \"S010\"]]", "V001", "V002", "V003");
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"personSkills": [["INVALID"]]}}""")
                .andExpect(status().isBadRequest());
    }

    @Test
    void maxCareerYearsExcludesUpperBoundAndUnknownCareer() throws Exception {
        var participations = List.of(participation("P1001", "a", "2026-01-01", "2026-02-01", false));
        sync.sync(new CareerGraph(new Employee("V001", "V001", null), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V002", "V002", 3.0), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V003", "V003", 7.0), participations, List.of()), LOAD_DATE);
        sync.sync(new CareerGraph(new Employee("V004", "V004", 12.0), participations, List.of()), LOAD_DATE);

        // maxCareerYears는 미만 기준([min, max))이며 경력 미상(null)은 제외한다.
        assertEmployees("\"maxCareerYears\": 7", "V002");
        assertEmployees("\"minCareerYears\": 7, \"maxCareerYears\": 15", "V003", "V004");
        for (String invalid : List.of(
                "{\"minCareerYears\": 10, \"maxCareerYears\": 5}",
                "{\"minCareerYears\": 5, \"maxCareerYears\": 5}",
                "{\"maxCareerYears\": 0}")) {
            search("{\"type\": \"query\", \"intent\": \"employee_search\", \"filters\": " + invalid + "}")
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void keepsEmployeeLevelSkillMatchingWhenProjectConditionPresent() throws Exception {
        var financeProject = new Project("P1001", "P1001", "운영", 2026, false, List.of("D07"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        var retailProject = new Project("P2001", "P2001", "운영", 2026, false, List.of("D02"),
                List.of(new Client("C99", "타사", "기타")));

        // V001: 금융 프로젝트(P1001)에서 S001 사용
        load("V001", List.of(new Participation(financeProject, "a", List.of("R14"), List.of("S001"),
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"), false, null, FactSource.JEV, 0.9)),
                List.of(skill("S001", "Java", SkillOrigin.PROJECT)));
        // V002: 금융 프로젝트(P1001)는 S009, 다른 프로젝트(P2001)에서 S001 사용
        load("V002", List.of(
                new Participation(financeProject, "b1", List.of("R14"), List.of("S009"),
                        LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"), false, null, FactSource.JEV, 0.9),
                new Participation(retailProject, "b2", List.of("R14"), List.of("S001"),
                        LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), false, null, FactSource.JEV, 0.9)),
                List.of(skill("S001", "Java", SkillOrigin.PROJECT), skill("S009", "Spring", SkillOrigin.PROJECT)));
        // V003: 금융 프로젝트(P1001)에 참여했고 Java는 보유기술(MS132)에만 있음
        load("V003", List.of(new Participation(financeProject, "c", List.of("R14"), List.of(),
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"), false, null, FactSource.JEV, 0.9)),
                List.of(skill("MS132", "Java", SkillOrigin.PROFILE)));
        // V004: 다른 프로젝트(P2001)에서만 Java 사용 (금융 경험 없음)
        load("V004", List.of(new Participation(retailProject, "d", List.of("R14"), List.of("S001"),
                LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"), false, null, FactSource.JEV, 0.9)),
                List.of(skill("S001", "Java", SkillOrigin.PROJECT)));

        // 프로젝트 조건이 함께 있어도 기존처럼 직원 단위 기술(참여·보유기술)과 프로젝트 이력을 각각 만족하면 매칭된다.
        assertEmployees("\"domainIds\": [\"D07\"], \"skillIds\": [\"S001\"], \"memberSkillIds\": [\"MS132\"]",
                "V001", "V002", "V003");
        // 복수 기술(skillMatch=all)도 서로 다른 참여에 걸쳐 보유하고 금융 프로젝트 경험이 있으면 매칭된다.
        assertEmployees("\"domainIds\": [\"D07\"], \"skillIds\": [\"S001\", \"S009\"]", "V002");
        assertEmployees("\"clientIds\": [\"C02\"], \"personSkills\": [[\"S001\", \"S002\"]]",
                "V001", "V002", "V003");
    }

    @Test
    void capsEmployeeSearchAtFiftyAndAllowsHigherLimitForProjectReview() throws Exception {
        for (int i = 0; i < 55; i++) {
            String projectId = String.format("P%04d", 1000 + i);
            load("V" + (100 + i), List.of(
                    participation("P1000", "r-shared-" + i, "2026-01-01", "2026-02-01", false),
                    participation(projectId, "r-own-" + i, "2025-01-01", "2025-02-01", false)), List.of());
        }

        // 인력 검색은 기존 상한(50)을 유지한다.
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1000"]}, "limit": 100}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results", hasSize(50)));
        // 집계 목적(project_review)은 50개를 넘어 최대 1000개까지 조회할 수 있다.
        search("""
                {"type": "query", "intent": "project_review", "filters": {"clientIds": ["C02"]}, "limit": 100}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results", hasSize(55)));
    }

    @Test
    void findsEmployeeByTheNameInTheGraph() throws Exception {
        load("V001", participation("P1001", "a", "2026-01-01", "2026-02-01", false));
        load("V002", participation("P1001", "b", "2026-01-01", "2026-02-01", false));

        search("""
                {"type": "query", "intent": "employee_search", "filters": {}, "target": {"employeeName": "V002"}}""")
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V002"))));
    }

    @Test
    void findsJavaDevelopersByJobAndSkill() throws Exception {
        // "자바 개발자 찾아줘": AI가 자바는 기술 S001, 개발자는 직무 J05로 바꾼다.
        load(withJobs("V001", List.of("J02", "J05"), List.of("G3"), List.of("SS10")),
                List.of(work("P1001", "a", "S001")), List.of());
        load(withJobs("V002", List.of("J02"), List.of("G3"), List.of("SS04")),
                List.of(work("P1001", "b", "S001")), List.of());
        load(withJobs("V003", List.of("J05"), List.of("G4"), List.of("SS10")),
                List.of(work("P1001", "c", "S009")), List.of());

        assertEmployees("\"skillIds\": [\"S001\"], \"jobIds\": [\"J05\"]", "V001");
        assertEmployees("\"jobIds\": [\"J05\"]", "V001", "V003");
        assertEmployees("\"skillsetIds\": [\"SS10\"], \"jobGradeIds\": [\"G3\"]", "V001");
    }

    @Test
    void employeeResultsCarryRankingEvidence() throws Exception {
        load(withJobs("V001", List.of("J05"), List.of(), List.of("SS10", "SS13")), List.of(
                work("P1001", "a", "S001"), participation("P1002", "b", "2025-03-01", null, true),
                participation("P1003", "c", null, null, false)), List.of(
                skill("S001", "Java", SkillOrigin.PROJECT), skill("MS132", "Java", SkillOrigin.PROFILE)));

        search("""
                {"type": "query", "intent": "employee_search", "filters": {"projectIds": ["P1001"]}}""")
                .andExpect(jsonPath("$.results[0].careerYears", is(10.0)))
                .andExpect(jsonPath("$.results[0].availableFrom", nullValue()))
                .andExpect(jsonPath("$.results[0].jobIds", is(List.of("J05"))))
                .andExpect(jsonPath("$.results[0].jobId").doesNotExist())
                .andExpect(jsonPath("$.results[0].skillsetIds", is(List.of("SS10", "SS13"))))
                .andExpect(jsonPath("$.results[0].memberSkillIds", is(List.of("MS132"))))
                .andExpect(jsonPath("$.results[0].projects[*].projectId", is(List.of("P1001", "P1002", "P1003"))))
                .andExpect(jsonPath("$.results[0].projects[0].roleIds", is(List.of("R14"))))
                .andExpect(jsonPath("$.results[0].projects[0].skillIds", is(List.of("S001"))))
                .andExpect(jsonPath("$.results[0].projects[0].start", is("2026-01")))
                .andExpect(jsonPath("$.results[0].projects[0].end", is("2026-02")))
                .andExpect(jsonPath("$.results[0].projects[1].end", nullValue()))
                .andExpect(jsonPath("$.results[0].projects[2].start", nullValue()));
    }

    @Test
    void similarExperienceSharesSkillsAndKeepsOtherConditions() throws Exception {
        load("V001", List.of(work("P1001", "a", "S001")), List.of(skill("S001", "Java", SkillOrigin.PROJECT)));
        load("V002", List.of(work("P1002", "b", "S001")), List.of(skill("S001", "Java", SkillOrigin.PROJECT)));
        load("V003", List.of(work("P1003", "c", "S002")), List.of(skill("S002", "C", SkillOrigin.PROJECT)));

        search("""
                {"type": "query", "intent": "similar_experience", "filters": {}, "target": {"similarToProjectId": "P1001"}}""")
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V001", "V002"))))
                .andExpect(jsonPath("$.results[0].projects[0].projectId", is("P1001")));
        search("""
                {"type": "query", "intent": "similar_experience", "filters": {"projectIds": ["P1002"]},
                 "target": {"similarToProjectId": "P1001"}}""")
                .andExpect(jsonPath("$.results[*].employeeId", is(List.of("V002"))));
        search("""
                {"type": "query", "intent": "similar_experience", "filters": {"projectIds": ["P1003"]},
                 "target": {"similarToProjectId": "P1001"}}""")
                .andExpect(jsonPath("$.results", hasSize(0)));
    }

    @Test
    void projectReviewReturnsEndedProjectsWithEveryParticipant() throws Exception {
        for (int i = 0; i < 60; i++) {
            load("V" + (100 + i), List.of(work("P1001", "a" + i, "S" + (100 + i))), List.of());
        }
        load("V100", List.of(work("P1001", "a0", "S100"), work("P1001", "again", "S100")), List.of());
        load("V900", participation("P1002", "b", "2025-01-01", null, true));
        load("V901", participation("P1003", "c", "2025-01-01", null, false));

        search("""
                {"type": "query", "intent": "project_review", "filters": {"clientIds": ["C02"], "projectStatus": "ended"}}""")
                .andExpect(jsonPath("$.results[*].projectId", is(List.of("P1001"))))
                .andExpect(jsonPath("$.results[0].requiredSkills", hasSize(60)))
                .andExpect(jsonPath("$.results[0].participants", hasSize(60)))
                .andExpect(jsonPath("$.results[0].participants[0].roleIds", is(List.of("R14"))))
                .andExpect(jsonPath("$.graph.nodes[*].id", is(List.of("PROJECT:P1001"))));
        search("""
                {"type": "query", "intent": "project_review", "filters": {"clientIds": ["C02"]}}""")
                .andExpect(jsonPath("$.results[*].projectId", is(List.of("P1001", "P1002", "P1003"))));
        search("""
                {"type": "query", "intent": "project_review", "filters": {"projectIds": ["P1001"], "roleIds": ["R99"]}}""")
                .andExpect(jsonPath("$.results", hasSize(0)));
    }

    @Test
    void expandsOnlyChosenRelationships() throws Exception {
        load("V001", List.of(participation("P1001", "V001:1", "2026-01-01", "2026-06-30", false)),
                List.of(skill("S100", "Java", SkillOrigin.PROJECT)));
        load("V002", participation("P1001", "V002:1", "2026-01-01", "2026-06-30", false));

        expand("EMPLOYEE:V001", "types=PARTICIPATED_IN")
                .andExpect(jsonPath("$.nodes[*].id", is(List.of("PROJECT:P1001"))))
                .andExpect(jsonPath("$.nodes[0].label", is("P1001")))
                .andExpect(jsonPath("$.nodes[0].type", is("PROJECT")))
                .andExpect(jsonPath("$.nodes[0].properties.projectId", is("P1001")))
                .andExpect(jsonPath("$.edges[0].id", is("EMPLOYEE:V001-PARTICIPATED_IN-PROJECT:P1001")))
                .andExpect(jsonPath("$.edges[0].source", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.edges[0].target", is("PROJECT:P1001")))
                .andExpect(jsonPath("$.nextCursor", nullValue()));
        expand("EMPLOYEE:V001", "types=HAS_SKILL").andExpect(jsonPath("$.nodes[*].id", is(List.of("SKILL:S100"))));
        expand("EMPLOYEE:V001", "types=WORKED_WITH").andExpect(jsonPath("$.nodes[*].id", is(List.of("EMPLOYEE:V002"))));
        // 프로젝트에서 펼쳐도 관계 방향은 직원 → 프로젝트다.
        expand("PROJECT:P1001", "types=PARTICIPATED_IN,FOR_CLIENT")
                .andExpect(jsonPath("$.nodes[*].id",
                        containsInAnyOrder("EMPLOYEE:V001", "EMPLOYEE:V002", "CLIENT:C02")))
                .andExpect(jsonPath("$.edges[?(@.type == 'PARTICIPATED_IN')].target",
                        everyItem(is("PROJECT:P1001"))));
        expand("CLIENT:C02", "types=FOR_CLIENT").andExpect(jsonPath("$.nodes[*].id", is(List.of("PROJECT:P1001"))));
        expand("SKILL:S100", "types=FOR_CLIENT")
                .andExpect(jsonPath("$.nodes", hasSize(0)))
                .andExpect(jsonPath("$.nextCursor", nullValue()));
        expand("EMPLOYEE:V001", "").andExpect(jsonPath("$.nodes", hasSize(3)));
    }

    @Test
    void readsTheRestWithCursor() throws Exception {
        load("V001", projects(15), List.of());

        expand("EMPLOYEE:V001", "types=PARTICIPATED_IN")
                .andExpect(jsonPath("$.nodes", hasSize(10)))
                .andExpect(jsonPath("$.edges", hasSize(10)))
                .andExpect(jsonPath("$.nextCursor", is("10")));
        expand("EMPLOYEE:V001", "types=PARTICIPATED_IN&cursor=10")
                .andExpect(jsonPath("$.nodes", hasSize(5)))
                .andExpect(jsonPath("$.edges[*].type", everyItem(is("PARTICIPATED_IN"))))
                .andExpect(jsonPath("$.nextCursor", nullValue()));
    }

    @Test
    void detailCountsNeighborsByType() throws Exception {
        load("V001", projects(15), List.of(skill("S100", "Java", SkillOrigin.PROJECT)));

        mockMvc.perform(get("/api/v1/graph/nodes/EMPLOYEE:V001")).andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.type", is("EMPLOYEE")))
                // 같은 프로젝트의 다른 행은 한 번만 센다.
                .andExpect(jsonPath("$.neighborCounts.PROJECT", is(15)))
                .andExpect(jsonPath("$.neighborCounts.SKILL", is(1)))
                .andExpect(jsonPath("$.neighborCounts.CLIENT", is(0)))
                .andExpect(jsonPath("$.properties.employeeId", is("V001")));
        for (String path : List.of("", "/neighbors")) {
            mockMvc.perform(get("/api/v1/graph/nodes/EMPLOYEE:NONE" + path)).andExpect(status().isNotFound());
        }
    }

    @Test
    void rejectsInvalidParameters() throws Exception {
        for (String query : List.of("types=DELETE_ALL", "limit=11", "limit=0", "cursor=-1", "cursor=abc")) {
            mockMvc.perform(get("/api/v1/graph/nodes/EMPLOYEE:V001/neighbors?" + query))
                    .andExpect(status().isBadRequest());
        }
        for (String query : List.of("limitNodes=11", "limitNodes=0", "depth=0", "depth=3", "limitEdges=201",
                "nodeTypes=TEAM")) {
            mockMvc.perform(get("/api/v1/graph?" + query)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void browsesAroundCenter() throws Exception {
        load("V001", List.of(participation("P1001", "V001:1", "2026-01-01", "2026-06-30", false)),
                List.of(skill("S100", "Java", SkillOrigin.PROJECT)));

        browse("centerNodeId=EMPLOYEE:V001")
                .andExpect(jsonPath("$.truncated", is(false)))
                .andExpect(jsonPath("$.nodes[0].id", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.nodes[*].id",
                        containsInAnyOrder("EMPLOYEE:V001", "PROJECT:P1001", "SKILL:S100")))
                .andExpect(jsonPath("$.nodes[0].properties.employeeId", is("V001")))
                .andExpect(jsonPath("$.edges", hasSize(2)));
        // 한 단계 더 가면 프로젝트의 고객사가 나온다.
        browse("centerNodeId=EMPLOYEE:V001&depth=2")
                .andExpect(jsonPath("$.nodes[*].id",
                        containsInAnyOrder("EMPLOYEE:V001", "PROJECT:P1001", "SKILL:S100", "CLIENT:C02")))
                .andExpect(jsonPath("$.edges", hasSize(3)));
        browse("centerNodeId=EMPLOYEE:V001&depth=2&nodeTypes=SKILL")
                .andExpect(jsonPath("$.nodes[*].id", containsInAnyOrder("EMPLOYEE:V001", "SKILL:S100")));
        browse("").andExpect(jsonPath("$.nodes", hasSize(4))).andExpect(jsonPath("$.truncated", is(false)));
        browse("centerNodeId=EMPLOYEE:NONE").andExpect(jsonPath("$.nodes", hasSize(0)));
    }

    @Test
    void browseShowsAtMostTenNodes() throws Exception {
        load("V001", projects(15), List.of());

        for (String query : List.of("centerNodeId=EMPLOYEE:V001", "centerNodeId=EMPLOYEE:V001&depth=2", "")) {
            browse(query)
                    .andExpect(jsonPath("$.nodes", hasSize(10)))
                    .andExpect(jsonPath("$.truncated", is(true)));
        }
        browse("centerNodeId=EMPLOYEE:V001&limitEdges=2")
                .andExpect(jsonPath("$.edges", hasSize(2)))
                .andExpect(jsonPath("$.truncated", is(true)));
    }

    @Test
    void overviewReturnsEveryNodeWithoutLimit() throws Exception {
        load("V001", projects(15), List.of(skill("S100", "Java", SkillOrigin.PROJECT)));
        load("V002", participation("P1000", "V002:1", "2026-01-01", "2026-02-01", false));

        // 탐색 API의 노드 10개 한도와 달리 전체가 나온다: 직원 2 + 프로젝트 15 + 기술 1 + 고객사 1
        overview("")
                .andExpect(jsonPath("$.nodes", hasSize(19)))
                .andExpect(jsonPath("$.countsByType.EMPLOYEE", is(2)))
                .andExpect(jsonPath("$.countsByType.PROJECT", is(15)))
                .andExpect(jsonPath("$.countsByType.SKILL", is(1)))
                .andExpect(jsonPath("$.countsByType.CLIENT", is(1)))
                // 연결 많은 순. 같은 프로젝트의 두 참여 행은 이웃 하나로 센다.
                .andExpect(jsonPath("$.nodes[0].id", is("EMPLOYEE:V001")))
                .andExpect(jsonPath("$.nodes[0].type", is("EMPLOYEE")))
                .andExpect(jsonPath("$.nodes[0].label", is("V001")))
                .andExpect(jsonPath("$.nodes[0].degree", is(17)))
                .andExpect(jsonPath("$.nodes[1].id", is("CLIENT:C02")))
                .andExpect(jsonPath("$.nodes[1].degree", is(15)))
                .andExpect(jsonPath("$.nodes[?(@.id == 'PROJECT:P1000')].degree", is(List.of(3))))
                .andExpect(jsonPath("$.nodes[?(@.id == 'EMPLOYEE:V002')].degree", is(List.of(2))))
                .andExpect(jsonPath("$.nodes[0].properties").doesNotExist());
        overview("nodeTypes=EMPLOYEE,CLIENT")
                .andExpect(jsonPath("$.nodes[*].id", is(List.of("EMPLOYEE:V001", "CLIENT:C02", "EMPLOYEE:V002"))))
                .andExpect(jsonPath("$.countsByType.length()", is(2)))
                .andExpect(jsonPath("$.countsByType.EMPLOYEE", is(2)))
                .andExpect(jsonPath("$.countsByType.CLIENT", is(1)));
    }

    @Test
    void overviewLeavesOutIsolatedNodesByDefault() throws Exception {
        load("V001", List.of(), List.of(skill("S100", "Java", SkillOrigin.PROJECT)));
        neo4j.query("CREATE (:Skill {skillId: 'S999', name: '고립 기술'})").run();
        neo4j.query("CREATE (:Employee {employeeId: 'V999', name: 'V999'})").run();

        overview("")
                .andExpect(jsonPath("$.nodes[*].id", is(List.of("EMPLOYEE:V001", "SKILL:S100"))))
                .andExpect(jsonPath("$.countsByType.SKILL", is(1)));
        overview("includeIsolated=true")
                .andExpect(jsonPath("$.nodes[*].id",
                        is(List.of("EMPLOYEE:V001", "SKILL:S100", "EMPLOYEE:V999", "SKILL:S999"))))
                .andExpect(jsonPath("$.nodes[?(@.id == 'SKILL:S999')].degree", is(List.of(0))))
                .andExpect(jsonPath("$.countsByType.SKILL", is(2)))
                .andExpect(jsonPath("$.countsByType.PROJECT", is(0)));
        overview("includeIsolated=true&nodeTypes=SKILL")
                .andExpect(jsonPath("$.nodes[*].id", is(List.of("SKILL:S100", "SKILL:S999"))));
        for (String query : List.of("nodeTypes=TEAM", "includeIsolated=maybe")) {
            mockMvc.perform(get("/api/v1/graph/overview?" + query)).andExpect(status().isBadRequest());
        }
    }

    private void assertPeriod(String period, String... employeeIds) throws Exception {
        search("""
                {"type": "query", "intent": "employee_search", "filters": {"period": {%s}}}""".formatted(period))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", containsInAnyOrder(employeeIds)));
    }

    private void assertEmployees(String filters, String... employeeIds) throws Exception {
        search("{\"type\": \"query\", \"intent\": \"employee_search\", \"filters\": {" + filters + "}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[*].employeeId", containsInAnyOrder(employeeIds)));
    }

    /** 검색은 챗봇 질의 안에서 서비스로 직접 호출된다. 전사를 보는 HR로 찾는다. */
    private ResultActions search(String body) {
        return new GraphSearchCall(searchService, jsonMapper, validator).search(new Viewer(Role.HR, null), body);
    }

    private ResultActions expand(String nodeId, String query) throws Exception {
        return mockMvc.perform(get("/api/v1/graph/nodes/" + nodeId + "/neighbors?" + query)).andExpect(status().isOk());
    }

    private ResultActions browse(String query) throws Exception {
        return mockMvc.perform(get("/api/v1/graph?" + query)).andExpect(status().isOk());
    }

    private ResultActions overview(String query) throws Exception {
        return mockMvc.perform(get("/api/v1/graph/overview?" + query)).andExpect(status().isOk());
    }

    /** 프로젝트 count개에 참여하고, 첫 프로젝트에는 한 번 더 참여한다. */
    private static List<Participation> projects(int count) {
        var participations = new ArrayList<Participation>();
        for (int i = 0; i < count; i++) {
            participations.add(participation("P" + (1000 + i), "V001:" + i, "2026-01-01", "2026-02-01", false));
        }
        participations.add(participation("P1000", "V001:99", "2025-01-01", "2025-02-01", false));
        return participations;
    }

    private void load(String employeeId, Participation participation) {
        load(employeeId, List.of(participation), List.of());
    }

    private void load(String employeeId, List<Participation> participations, List<SkillLink> skills) {
        load(new Employee(employeeId, employeeId, 10.0), participations, skills);
    }

    private void load(Employee employee, List<Participation> participations, List<SkillLink> skills) {
        sync.sync(new CareerGraph(employee, participations, skills), LOAD_DATE);
    }

    private static Employee withJobs(String employeeId, List<String> jobIds, List<String> jobGradeIds,
                                     List<String> skillsetIds) {
        return new Employee(employeeId, employeeId, 10.0, jobIds, jobGradeIds, skillsetIds);
    }

    private static Participation work(String projectId, String rowId, String... skillIds) {
        return participation(projectId, rowId, "2026-01-01", "2026-02-01", false, List.of(skillIds));
    }

    private static Participation participation(String projectId, String rowId, String start, String end,
                                               boolean ongoing) {
        return participation(projectId, rowId, start, end, ongoing, List.of());
    }

    private static Participation participation(String projectId, String rowId, String start, String end,
                                               boolean ongoing, List<String> skillIds) {
        var project = new Project(projectId, projectId, "운영", 2026, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        return new Participation(project, rowId, List.of("R14"), skillIds,
                start == null ? null : LocalDate.parse(start), end == null ? null : LocalDate.parse(end),
                ongoing, null, FactSource.JEV, 0.9);
    }

    private static SkillLink skill(String id, String name, SkillOrigin origin) {
        return new SkillLink(new Skill(id, name, null), origin, List.of("V001:1"), FactSource.JEV, 0.9);
    }
}
