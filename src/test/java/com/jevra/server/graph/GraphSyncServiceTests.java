package com.jevra.server.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.graph.GraphSyncRepository.Command;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@Import({TestcontainersConfiguration.class, GraphSyncServiceTests.Neo4jConfig.class})
class GraphSyncServiceTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);

    @TestConfiguration(proxyBeanMethods = false)
    static class Neo4jConfig {
        @Bean
        @ServiceConnection
        Neo4jContainer neo4jContainer() {
            return new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"));
        }
    }

    @Autowired
    GraphSyncService service;

    @Autowired
    Neo4jClient neo4j;

    @MockitoSpyBean
    GraphSyncRepository repository;

    @BeforeEach
    void clean() {
        reset(repository);
        neo4j.query("MATCH (n) DETACH DELETE n").run();
    }

    @Test
    void syncsOneEmployee() {
        service.sync(person("V001", "P1"), LOAD_DATE);

        assertThat(nodes()).isEqualTo(5);
        assertThat(relationships("PARTICIPATED_IN")).isEqualTo(1);
        assertThat(relationships("HAS_SKILL")).isEqualTo(2);
        assertThat(relationships("FOR_CLIENT")).isEqualTo(1);
        assertThat(relationships("WORKED_WITH")).isZero();
        assertThat(count("MATCH (:Employee {employeeId: 'V001', careerYears: 10.5})-[r:PARTICIPATED_IN]->"
                + "(:Project {projectId: 'P1', isInternal: false}) WHERE r.roles = ['R14'] AND r.skillIds = ['S187'] "
                + "AND r.startDate = '2026-01-01' AND r.source = 'JEV' RETURN count(r) AS c")).isEqualTo(1);
    }

    @Test
    void syncingSameEmployeeTwiceDoesNotDuplicate() {
        service.sync(person("V001", "P1"), LOAD_DATE);
        service.sync(person("V002", "P1"), LOAD_DATE);
        service.sync(person("V001", "P1"), LOAD_DATE);

        assertThat(nodes()).isEqualTo(6);
        assertThat(relationships("PARTICIPATED_IN")).isEqualTo(2);
        assertThat(relationships("HAS_SKILL")).isEqualTo(4);
        assertThat(relationships("FOR_CLIENT")).isEqualTo(1);
        assertThat(relationships("WORKED_WITH")).isEqualTo(1);
    }

    @Test
    void removesItemsMissingFromNewGraph() {
        service.sync(person("V001", "P1"), LOAD_DATE);
        service.sync(person("V002", "P1"), LOAD_DATE);

        service.sync(new CareerGraph(new Employee("V001", "V001", null), List.of(), List.of()), LOAD_DATE);

        assertThat(count("MATCH (:Employee {employeeId: 'V001'})-[r]-() RETURN count(r) AS c")).isZero();
        assertThat(relationships("PARTICIPATED_IN")).isEqualTo(1);
        assertThat(relationships("HAS_SKILL")).isEqualTo(2);
        assertThat(count("MATCH (e:Employee {employeeId: 'V001'}) WHERE e.careerYears IS NULL RETURN count(e) AS c"))
                .isEqualTo(1);
    }

    @Test
    void storesJobsAsEmployeePropertiesAndOverwritesThem() {
        var developer = new Employee("V001", "V001", 10.5, List.of("J05", "J02"), List.of("G3"), List.of("SS10"));
        service.sync(new CareerGraph(developer, List.of(), List.of()), LOAD_DATE);

        assertThat(count("MATCH (e:Employee {employeeId: 'V001'}) WHERE e.jobIds = ['J02', 'J05'] "
                + "AND e.jobGradeIds = ['G3'] AND e.skillsetIds = ['SS10'] RETURN count(e) AS c")).isEqualTo(1);
        assertThat(nodes()).as("직무는 노드로 만들지 않는다").isEqualTo(1);

        service.sync(new CareerGraph(new Employee("V001", "V001", 10.5, List.of("J03"), List.of(), List.of()),
                List.of(), List.of()), LOAD_DATE);

        assertThat(count("MATCH (e:Employee {employeeId: 'V001'}) WHERE e.jobIds = ['J03'] "
                + "AND e.jobGradeIds = [] AND e.skillsetIds = [] RETURN count(e) AS c"))
                .as("재적재하면 빠진 값이 남지 않는다").isEqualTo(1);
    }

    @Test
    void storesCertificationsAndTeams() {
        var employee = new Employee("V001", "유경은", 10.5, List.of(), List.of(), List.of(), List.of(),
                List.of("CERT002", "CERT001"), List.of("T086"));
        service.sync(new CareerGraph(employee, List.of(), List.of()), LOAD_DATE);

        assertThat(count("MATCH (e:Employee {employeeId: 'V001', name: '유경은'}) "
                + "WHERE e.certificationIds = ['CERT001', 'CERT002'] AND e.teamIds = ['T086'] RETURN count(e) AS c"))
                .isEqualTo(1);
    }

    @Test
    void storesSkillsetLevelsAndSkillProficiency() {
        var employee = new Employee("V001", "V001", 10.5, List.of("J05"), List.of("G3"), List.of("SS10", "SS11"),
                List.of(new CareerGraph.SkillsetLevel("SS11", "J05", 2, null, null),
                        new CareerGraph.SkillsetLevel("SS10", "J05", 4, 48, "G3")));
        var skills = List.of(new SkillLink(new Skill("MS009", "PyTorch", null), SkillOrigin.PROFILE,
                List.of("V001:9"), FactSource.JEV, 0.9, 3));
        service.sync(new CareerGraph(employee, List.of(), skills), LOAD_DATE);

        assertThat(count("MATCH (e:Employee {employeeId: 'V001'}) WHERE e.levelSkillsetIds = ['SS10', 'SS11'] "
                + "AND e.levelJobIds = ['J05', 'J05'] AND e.skillsetLevels = [4, 2] "
                + "AND e.skillsetCareerMonths = [48, -1] AND e.levelJobGradeIds = ['G3', ''] RETURN count(e) AS c"))
                .as("스킬셋 순서대로 같은 자리에 담고, 모르는 값은 -1과 빈 문자열").isEqualTo(1);
        assertThat(count("MATCH (:Employee {employeeId: 'V001'})-[r:HAS_SKILL {proficiency: 3}]->(:Skill {skillId: 'MS009'}) "
                + "RETURN count(r) AS c")).isEqualTo(1);
    }

    @Test
    void syncAllMatchesOneByOne() {
        var people = List.of(person("V001", "P1"), person("V002", "P1"), person("V003", "P2"));
        var result = service.syncAll(people, LOAD_DATE);

        assertThat(result.synced()).isEqualTo(3);
        assertThat(result.failures()).isEmpty();
        long nodes = nodes();
        long relationships = count("MATCH ()-[r]->() RETURN count(r) AS c");
        assertThat(relationships("WORKED_WITH")).isEqualTo(1);

        clean();
        people.forEach(graph -> service.sync(graph, LOAD_DATE));
        assertThat(nodes()).isEqualTo(nodes);
        assertThat(count("MATCH ()-[r]->() RETURN count(r) AS c")).isEqualTo(relationships);
    }

    @Test
    void rollsBackWholeEmployeeOnFailure() {
        service.sync(person("V001", "P1"), LOAD_DATE);
        doThrow(new IllegalStateException("실패")).when(repository).execute(eq(Command.UPSERT_CLIENTS), any());

        assertThatThrownBy(() -> service.sync(person("V001", "P2"), LOAD_DATE)).hasMessageContaining("실패");

        assertThat(count("MATCH (:Employee {employeeId: 'V001'})-[r:PARTICIPATED_IN]->(:Project {projectId: 'P1'}) "
                + "RETURN count(r) AS c")).isEqualTo(1);
        assertThat(count("MATCH (p:Project {projectId: 'P2'}) RETURN count(p) AS c")).isZero();
    }

    @Test
    void syncAllContinuesAfterOneFailure() {
        doThrow(new IllegalStateException("실패")).doCallRealMethod()
                .when(repository).execute(eq(Command.UPSERT_SKILLS), any());

        var result = service.syncAll(List.of(person("V001", "P1"), person("V002", "P1")), LOAD_DATE);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(result.failures()).containsOnlyKeys("V001");
        assertThat(count("MATCH (e:Employee) RETURN count(e) AS c")).isEqualTo(1);
    }

    private static CareerGraph person(String employeeId, String projectId) {
        var project = new Project(projectId, projectId, "운영", null, false, List.of("D01"),
                List.of(new Client("C02", "SK텔레콤", null)));
        var participation = new Participation(project, employeeId + ":51", List.of("R14"), List.of("S187"),
                START, END, false, null, FactSource.JEV, 0.95);
        return new CareerGraph(new Employee(employeeId, employeeId, 10.5), List.of(participation), List.of(
                link("S187", SkillOrigin.PROJECT, employeeId), link("MS009", SkillOrigin.PROFILE, employeeId)));
    }

    private static SkillLink link(String skillId, SkillOrigin origin, String employeeId) {
        return new SkillLink(new Skill(skillId, "PyTorch", null), origin, List.of(employeeId + ":51"),
                FactSource.JEV, null);
    }

    private long nodes() {
        return count("MATCH (n) RETURN count(n) AS c");
    }

    private long relationships(String type) {
        return count("MATCH ()-[r:" + type + "]->() RETURN count(r) AS c");
    }

    private long count(String query) {
        return neo4j.query(query).fetchAs(Long.class).one().orElseThrow();
    }
}
