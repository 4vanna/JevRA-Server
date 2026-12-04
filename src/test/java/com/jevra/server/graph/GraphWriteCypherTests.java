package com.jevra.server.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.exceptions.ClientException;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

/** 쓰기용 Cypher를 배포 환경과 같은 버전의 Neo4j에서 실행해 확인한다. */
class GraphWriteCypherTests {
    private static final Neo4jContainer NEO4J = new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"));
    private static final String LOAD_DATE = "2026-11-30";
    private static Driver driver;

    @BeforeAll
    static void start() {
        NEO4J.start();
        driver = GraphDatabase.driver(NEO4J.getBoltUrl(), AuthTokens.basic("neo4j", NEO4J.getAdminPassword()));
        createConstraints();
    }

    @AfterAll
    static void stop() {
        driver.close();
        NEO4J.stop();
    }

    @BeforeEach
    void clean() {
        driver.executableQuery("MATCH (n) DETACH DELETE n").execute();
    }

    @Test
    void constraintsCanBeCreatedAgainAndRejectDuplicateIds() {
        createConstraints();
        employee("V001");

        assertThatThrownBy(() -> driver.executableQuery("CREATE (:Employee {employeeId: 'V001'})").execute())
                .isInstanceOf(ClientException.class);
        assertThat(count("SHOW CONSTRAINTS YIELD name RETURN count(*) AS c")).isEqualTo(4);
    }

    @Test
    void loadingTwiceDoesNotDuplicate() {
        for (int i = 0; i < 2; i++) {
            employee("V001");
            participations("V001", row("P1", "V001:51", "2026-01-01", "2026-06-30"),
                    row("P1", "V001:60", "2025-01-01", "2025-06-30"));
            skills("V001", skill("S187", "PROJECT"), skill("MS009", "PROFILE"));
            clients("P1", "C02");
        }

        assertThat(count("MATCH (n) RETURN count(n) AS c")).isEqualTo(5);
        assertThat(count("MATCH ()-[r:PARTICIPATED_IN]->() RETURN count(r) AS c")).isEqualTo(2);
        assertThat(count("MATCH ()-[r:HAS_SKILL]->() RETURN count(r) AS c")).isEqualTo(2);
        assertThat(count("MATCH ()-[r:FOR_CLIENT]->() RETURN count(r) AS c")).isEqualTo(1);
    }

    @Test
    void onlyProfileSkillHasMemberSkillId() {
        employee("V001");
        skills("V001", skill("S187", "PROJECT"), skill("MS009", "PROFILE"));

        assertThat(count("MATCH (s:Skill {skillId: 'MS009', memberSkillId: 'MS009'}) RETURN count(s) AS c")).isEqualTo(1);
        assertThat(count("MATCH (s:Skill {skillId: 'S187'}) WHERE s.memberSkillId IS NULL RETURN count(s) AS c"))
                .isEqualTo(1);
    }

    @Test
    void clearingEmployeeKeepsOtherEmployees() {
        for (var id : List.of("V001", "V002")) {
            employee(id);
            participations(id, row("P1", id + ":51", "2026-01-01", "2026-06-30"));
            skills(id, skill("S187", "PROJECT"));
        }

        run("graph-clear-employee.cypher", Map.of("employeeId", "V001"));

        assertThat(count("MATCH (:Employee {employeeId: 'V001'})-[r]->() RETURN count(r) AS c")).isZero();
        assertThat(count("MATCH (:Employee {employeeId: 'V002'})-[r]->() RETURN count(r) AS c")).isEqualTo(2);
        assertThat(count("MATCH (n) RETURN count(n) AS c")).isEqualTo(4);
    }

    @Test
    void replacesClientsWithStandardList() {
        employee("V001");
        participations("V001", row("P1", "V001:51", "2026-01-01", "2026-06-30"));
        clients("P1", "C01");
        clients("P1", "C02");

        assertThat(count("MATCH (:Project)-[:FOR_CLIENT]->(:Client {clientId: 'C02'}) RETURN count(*) AS c")).isEqualTo(1);
        assertThat(count("MATCH ()-[r:FOR_CLIENT]->() RETURN count(r) AS c")).isEqualTo(1);

        clients("P1");
        assertThat(count("MATCH ()-[r:FOR_CLIENT]->() RETURN count(r) AS c")).isZero();
    }

    @Test
    void connectsFromThirtyDaysInclusive() {
        // 1/1~1/30은 30일, 1/1~1/29는 29일
        assertThat(workedWith(row("P1", "a", "2026-01-01", "2026-01-30"),
                row("P1", "b", "2026-01-01", "2026-12-31"))).isEqualTo(1);
        assertThat(workedWith(row("P1", "a", "2026-01-01", "2026-01-29"),
                row("P1", "b", "2026-01-01", "2026-12-31"))).isZero();
        assertThat(workedWith(row("P1", "a", "2026-01-01", "2026-02-15"),
                row("P1", "b", "2026-01-20", "2026-03-31"))).isZero();
        assertThat(workedWith(row("P1", "a", "2026-01-01", "2026-03-31"),
                row("P1", "b", "2026-05-01", "2026-12-31"))).isZero();
        assertThat(workedWith(row("P1", "a", "2026-01-01", "2026-12-31"),
                row("P2", "b", "2026-01-01", "2026-12-31"))).isZero();
    }

    @Test
    void ongoingCountsUntilLoadDateAndUnknownPeriodIsExcluded() {
        assertThat(workedWith(ongoing("P1", "a", "2026-01-01"), ongoing("P1", "b", "2026-11-01"))).isEqualTo(1);
        assertThat(workedWith(ongoing("P1", "a", "2026-01-01"), ongoing("P1", "b", "2026-11-02"))).isZero();
        assertThat(workedWith(row("P1", "a", null, null), row("P1", "b", "2026-01-01", "2026-12-31"))).isZero();
        assertThat(workedWith(row("P1", "a", "2026-01-01", null), row("P1", "b", "2026-01-01", "2026-12-31"))).isZero();
    }

    @Test
    void oneWorkedWithPerPairAcrossProjects() {
        pair("V001", row("P1", "a1", "2026-01-01", "2026-06-30"), row("P2", "a2", "2025-01-01", "2025-06-30"));
        pair("V002", row("P1", "b1", "2026-01-01", "2026-06-30"), row("P2", "b2", "2025-01-01", "2025-06-30"));
        rebuild(null);
        rebuild(null);

        assertThat(count("MATCH ()-[r:WORKED_WITH]->() RETURN count(r) AS c")).isEqualTo(1);
        assertThat(count("MATCH (:Employee {employeeId: 'V001'})-[r:WORKED_WITH]->(:Employee {employeeId: 'V002'}) "
                + "WHERE size(r.projectIds) = 2 AND r.startDate = '2025-01-01' AND r.endDate = '2026-06-30' "
                + "RETURN count(r) AS c")).isEqualTo(1);
    }

    @Test
    void rebuildingOneEmployeeKeepsOtherPairs() {
        for (var id : List.of("V001", "V002", "V003")) {
            pair(id, row("P1", id, "2026-01-01", "2026-06-30"));
        }
        rebuild(null);
        assertThat(count("MATCH ()-[r:WORKED_WITH]->() RETURN count(r) AS c")).isEqualTo(3);

        run("graph-clear-employee.cypher", Map.of("employeeId", "V002"));
        rebuild("V002");
        assertThat(count("MATCH ()-[r:WORKED_WITH]->() RETURN count(r) AS c")).isEqualTo(1);

        participations("V002", row("P1", "V002", "2026-01-01", "2026-06-30"));
        rebuild("V002");
        assertThat(count("MATCH ()-[r:WORKED_WITH]->() RETURN count(r) AS c")).isEqualTo(3);
    }

    private long workedWith(Map<String, Object> first, Map<String, Object> second) {
        clean();
        pair("V001", first);
        pair("V002", second);
        rebuild(null);
        return count("MATCH ()-[r:WORKED_WITH]->() RETURN count(r) AS c");
    }

    @SafeVarargs
    private void pair(String employeeId, Map<String, Object>... rows) {
        employee(employeeId);
        participations(employeeId, rows);
    }

    private static void createConstraints() {
        Arrays.stream(read("graph-constraints.cypher").split(";")).map(String::strip).filter(s -> !s.isEmpty())
                .forEach(statement -> driver.executableQuery(statement).execute());
    }

    private void employee(String id) {
        run("graph-upsert-employee.cypher", Map.of("employeeId", id, "name", id, "careerYears", 10.5,
                "jobIds", List.of(), "jobGradeIds", List.of(), "skillsetIds", List.of(), "skillsetLevels", List.of(),
                "certificationIds", List.of(), "teamIds", List.of()));
    }

    @SafeVarargs
    private void participations(String employeeId, Map<String, Object>... rows) {
        run("graph-upsert-participations.cypher", Map.of("employeeId", employeeId, "rows", List.of(rows)));
    }

    @SafeVarargs
    private void skills(String employeeId, Map<String, Object>... rows) {
        run("graph-upsert-skills.cypher", Map.of("employeeId", employeeId, "rows", List.of(rows)));
    }

    private void clients(String projectId, String... clientIds) {
        var clients = Arrays.stream(clientIds).map(id -> Map.of("clientId", id, "name", id, "groupName", "그룹")).toList();
        run("graph-upsert-clients.cypher", Map.of("rows", List.of(Map.of("projectId", projectId, "clients", clients))));
    }

    private void rebuild(String employeeId) {
        var parameters = new HashMap<String, Object>();
        parameters.put("employeeId", employeeId);
        parameters.put("loadDate", LOAD_DATE);
        run("graph-clear-worked-with.cypher", parameters);
        run("graph-rebuild-worked-with.cypher", parameters);
    }

    private static Map<String, Object> ongoing(String projectId, String rowId, String start) {
        var row = row(projectId, rowId, start, null);
        row.put("ongoing", true);
        return row;
    }

    private static Map<String, Object> row(String projectId, String rowId, String start, String end) {
        var row = new HashMap<String, Object>(Map.of(
                "projectId", projectId, "projectName", projectId, "businessType", "구축", "projectYear", 2026,
                "internal", false, "domainIds", List.of("D01"), "sourceRowId", rowId,
                "roleIds", List.of("R14"), "skillIds", List.of("S187"), "ongoing", false));
        row.put("startDate", start == null ? null : LocalDate.parse(start).toString());
        row.put("endDate", end == null ? null : LocalDate.parse(end).toString());
        row.put("durationMonths", null);
        row.put("source", "JEV");
        row.put("confidence", 0.95);
        return row;
    }

    private static Map<String, Object> skill(String id, String origin) {
        return Map.of("skillId", id, "name", "PyTorch", "kind", "AI", "origin", origin,
                "sourceRowIds", List.of("V001:51"), "source", "JEV", "confidence", 0.95);
    }

    private static void run(String file, Map<String, Object> parameters) {
        driver.executableQuery(read(file)).withParameters(parameters).execute();
    }

    private static long count(String query) {
        return driver.executableQuery(query).execute().records().get(0).get("c").asLong();
    }

    private static String read(String file) {
        try {
            return new ClassPathResource("cypher/" + file).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
