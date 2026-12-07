package com.jevra.server.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.jevra.server.Neo4jTestcontainersConfiguration;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.dto.GraphSearchRequest;
import com.jevra.server.dto.GraphSearchRequest.Filters;
import com.jevra.server.dto.GraphSearchRequest.Target;
import com.jevra.server.dto.GraphSearchResponse;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import com.jevra.server.service.GraphSearchService;
import com.jevra.server.service.TeamMemberRepository;
import com.jevra.server.service.Viewer;
import com.jevra.server.user.Role;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 성장 점검(growth_check): 대상 직원을 전사에서 같은 기술을 가진 직원들과 비교할 자료를 실제 Neo4j로 확인한다.
 *
 * <p>팀장 L1의 팀원은 M1(대상), M2, M3이다. O1~O4는 다른 팀이다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, Neo4jTestcontainersConfiguration.class})
class GrowthCheckTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);
    private static final Viewer LEADER = new Viewer(Role.TEAM_LEAD, "L1");
    private static final Viewer HR = new Viewer(Role.HR, null);

    @Autowired
    GraphSyncService sync;

    @Autowired
    GraphSearchService search;

    @Autowired
    Neo4jClient neo4j;

    @MockitoBean
    TeamMemberRepository teamMembers;

    @BeforeEach
    void setUp() {
        neo4j.query("MATCH (n) DETACH DELETE n").run();
        when(teamMembers.currentMembers(anyString())).thenReturn(List.of());
        when(teamMembers.currentMembers("L1")).thenReturn(List.of("M1", "M2", "M3"));
        load("M1", "김성장", 6.0, List.of(level("SS10", 2, 50, "G3"), level("SS20", 3, 12, "G3")), List.of());
        load("M2", "이팀원", 8.0, List.of(level("SS10", 3, 61, "G3")), List.of(proficiency("MS009", 2)));
        load("M3", "박팀원", 4.0, List.of(level("SS10", 4, 30, "G2")), List.of(proficiency("MS009", 3)));
        for (int i = 1; i <= 4; i++) {
            load("O" + i, "다른팀" + i, 5.0 + i,
                    List.of(level("SS10", i, 12 * i + 5, "G4"), level("SS20", 2, 24, "G4")),
                    List.of(proficiency("MS009", 1 + i % 3)));
        }
    }

    @Test
    void teamLeadSeesOwnMembersByNameAndOthersAnonymously() {
        var response = growthCheck(LEADER, Filters.EMPTY, "김성장");

        assertThat(response.status()).isEqualTo(GraphSearchResponse.Status.OK);
        assertThat(response.results()).extracting(row -> row.get("employeeId")).containsExactly("M1");
        assertThat(response.graph().nodes()).isEmpty();
        var compare = response.compare();
        assertThat(compare).containsEntry("status", "OK").containsEntry("basis", "SKILLSET")
                .containsEntry("skillset", Map.of("id", "SS10", "jobId", "J05"));
        assertThat(map(compare.get("target"))).containsEntry("id", "M1").containsEntry("name", "김성장")
                .as("직무 경력이 가장 긴 스킬셋: 50개월 → 4.2년").containsEntry("years", 4.2)
                .containsEntry("level", 2).containsEntry("grade", "G3");

        var holders = maps(compare.get("holders"));
        assertThat(holders).as("대상은 빼고 6명").hasSize(6);
        var named = holders.stream().filter(holder -> holder.containsKey("id")).toList();
        assertThat(named).extracting(holder -> holder.get("id")).containsExactlyInAnyOrder("M2", "M3");
        assertThat(named).filteredOn(holder -> "M2".equals(holder.get("id"))).singleElement()
                .satisfies(holder -> assertThat(holder).containsEntry("name", "이팀원").containsEntry("years", 5.1)
                        .containsEntry("level", 3).containsEntry("grade", "G3"));
        var anonymous = holders.stream().filter(holder -> !holder.containsKey("id")).toList();
        assertThat(anonymous).as("다른 팀은 경력·숙련도만").hasSize(4)
                .allSatisfy(holder -> assertThat(holder.keySet()).containsExactlyInAnyOrder("years", "level"));
        assertThat(anonymous).extracting(holder -> holder.get("years"))
                .as("1년 단위로 반올림: 17·29·41·53개월").containsExactlyInAnyOrder(1, 2, 3, 4);
        assertThat(holders.toString()).doesNotContain("O1", "다른팀");
    }

    @Test
    void hrSeesEveryoneByName() {
        var holders = maps(growthCheck(HR, Filters.EMPTY, "김성장").compare().get("holders"));

        assertThat(holders).extracting(holder -> holder.get("id"))
                .containsExactlyInAnyOrder("M2", "M3", "O1", "O2", "O3", "O4");
    }

    @Test
    void shufflesHolders() {
        var orders = new HashSet<List<Object>>();
        for (int i = 0; i < 20; i++) {
            orders.add(maps(growthCheck(HR, Filters.EMPTY, "김성장").compare().get("holders")).stream()
                    .map(holder -> holder.get("id")).toList());
        }
        assertThat(orders).as("순서로 사람을 짐작하지 못하게 매번 섞는다").hasSizeGreaterThan(1);
    }

    @Test
    void doesNotCompareWithFewerThanFiveHolders() {
        var filters = skillsets("SS20");
        var compare = growthCheck(LEADER, filters, "김성장").compare();

        assertThat(compare).containsEntry("status", "NOT_ENOUGH").containsEntry("basis", "SKILLSET")
                .containsEntry("holders", List.of()).containsEntry("target", null);
        assertThat((String) compare.get("message")).isNotBlank();
    }

    @Test
    void comparesTheAskedMemberSkillWithTotalCareer() {
        var filters = new Filters(null, List.of("MS999", "MS009"), null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
        var compare = growthCheck(LEADER, filters, "김성장").compare();

        assertThat(compare).containsEntry("status", "OK").containsEntry("basis", "MEMBER_SKILL");
        assertThat(map(compare.get("skillset"))).as("아무도 없는 MS999는 건너뛴다").containsEntry("id", "MS009");
        assertThat(map(compare.get("target"))).as("대상은 그 보유기술이 없어 0, 경력은 총 경력")
                .containsEntry("level", 0).containsEntry("years", 6.0);
        var holders = maps(compare.get("holders"));
        assertThat(holders).hasSize(6);
        assertThat(holders).filteredOn(holder -> "M3".equals(holder.get("id"))).singleElement()
                .satisfies(holder -> assertThat(holder).containsEntry("years", 4.0).containsEntry("level", 3));
    }

    @Test
    void sameNamesAreReturnedForTheChatbotToAsk() {
        load("M4", "김성장", 3.0, List.of(level("SS10", 1, 10, "G5")), List.of());
        when(teamMembers.currentMembers("L1")).thenReturn(List.of("M1", "M2", "M3", "M4"));

        var response = growthCheck(LEADER, Filters.EMPTY, "김성장");

        assertThat(response.results()).extracting(row -> row.get("employeeId")).containsExactlyInAnyOrder("M1", "M4");
        assertThat(response.compare()).isNull();
    }

    @Test
    void employeeOutsideTheScopeIsNotFound() {
        var response = growthCheck(LEADER, Filters.EMPTY, "다른팀1");

        assertThat(response.results()).isEmpty();
        assertThat(response.compare()).isNull();
    }

    @Test
    void tellsWhenTheTargetHasNoLevel() {
        load("M5", "정무숙", 3.0, List.of(), List.of());
        when(teamMembers.currentMembers("L1")).thenReturn(List.of("M5"));

        var compare = growthCheck(LEADER, Filters.EMPTY, "정무숙").compare();

        assertThat(compare).containsEntry("status", "NOT_ENOUGH").containsEntry("holders", List.of());
    }

    @Test
    void blankNameDoesNotListEveryone() {
        for (String name : new String[] {null, "", "  "}) {
            var response = growthCheck(HR, Filters.EMPTY, name);

            assertThat(response.results()).as("이름이 없으면 조회 범위 전체가 나가면 안 된다").isEmpty();
            assertThat(response.compare()).isNull();
        }
    }

    @Test
    void askedMemberSkillWithoutHoldersIsNotReplacedBySkillset() {
        var filters = new Filters(null, List.of("MS999"), null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
        var compare = growthCheck(LEADER, filters, "김성장").compare();

        assertThat(compare).as("스킬셋 비교로 바꾸지 않는다").containsEntry("status", "NOT_ENOUGH")
                .containsEntry("basis", "MEMBER_SKILL").containsEntry("holders", List.of())
                .containsEntry("target", null);
        assertThat(compare.get("message")).isEqualTo(GraphSearchService.NO_HOLDERS);
    }

    @Test
    void doesNotCompareWhenTheTargetHasNoCareer() {
        load("M6", "최경력", 3.0, List.of(new SkillsetLevel("SS10", "J05", 3, null, "G3")), List.of());
        when(teamMembers.currentMembers("L1")).thenReturn(List.of("M6"));

        var compare = growthCheck(LEADER, Filters.EMPTY, "최경력").compare();

        assertThat(compare).as("비교군처럼 경력이 없으면 비교하지 않는다").containsEntry("status", "NOT_ENOUGH")
                .containsEntry("basis", "SKILLSET").containsEntry("holders", List.of())
                .containsEntry("target", null);
        assertThat(compare.get("message")).isEqualTo(GraphSearchService.NO_CAREER);
    }

    private GraphSearchResponse growthCheck(Viewer viewer, Filters filters, String name) {
        return search.search(new GraphSearchRequest("query", null, "growth_check", filters,
                new Target(null, null, name), List.of(), 20), viewer);
    }

    private static Filters skillsets(String... ids) {
        return new Filters(null, null, null, null, null, null, null, null, null, null, List.of(ids), null, null,
                null, null, null, null, null, null);
    }

    private void load(String id, String name, double careerYears, List<SkillsetLevel> levels, List<SkillLink> skills) {
        var employee = new Employee(id, name, careerYears, List.of("J05"), List.of(),
                levels.stream().map(SkillsetLevel::skillsetId).toList(), levels);
        sync.sync(new CareerGraph(employee, List.of(), skills), LOAD_DATE);
    }

    private static SkillsetLevel level(String skillsetId, int level, int months, String grade) {
        return new SkillsetLevel(skillsetId, "J05", level, months, grade);
    }

    private static SkillLink proficiency(String memberSkillId, int proficiency) {
        return new SkillLink(new Skill(memberSkillId, memberSkillId, null), SkillOrigin.PROFILE, List.of("x:1"),
                FactSource.JEV, 0.9, proficiency);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
