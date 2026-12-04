package com.jevra.server.graph.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.GraphDatabase;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.testcontainers.neo4j.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

/** 작은 입력 파일로 읽기 → 변환 → 적재 → 비교를 확인한다. */
class GraphLoadTests {
    private static final LocalDate LOAD_DATE = LocalDate.of(2026, 11, 30);

    @TempDir
    Path ai;

    @BeforeEach
    void writeInput() throws IOException {
        write("config/standard.yml", """
                client:
                - {id: C02, client: SK텔레콤, group_name: SK그룹}
                - {id: C80, client: SK AX, group_name: SK그룹}
                project:
                - {id: P1, name: 관제, business_type: 운영, project_year: 2026, is_internal: false}
                - {id: P2, name: 사내, business_type: 구축, project_year: null, is_internal: true}
                project_client:
                - {project_id: P1, client_id: C02}
                - {project_id: P2, client_id: C80}
                project_domain:
                - {project_id: P1, domain_id: D01}
                skill:
                - {id: S187, skill: PyTorch, kind: AI}
                member_skill:
                - {id: MS009, skill: PyTorch, category: AI_ML}
                """);
        write("out/preprocessed/V001.json", """
                {"file_id": "V001", "member_id": "V001", "profile_career": {"total_years": 10.5}, "project": [
                  {"row_id": "V001:1", "start_date": {"value": "2026-01-01"}, "end_date": {"value": "2026-06-30", "ongoing": false}},
                  {"row_id": "V001:2", "start_date": {"value": null, "duration_months": 20}, "end_date": {"value": null}},
                  {"row_id": "V001:3", "start_date": {"value": "2026-06-30"}, "end_date": {"value": "2026-01-01"}},
                  {"row_id": "V001:4", "start_date": {"value": "2026-01-01"}, "end_date": {"value": null, "ongoing": true}}],
                 "member_skill": [{"row_id": "V001:9", "proficiency": "중"}]}
                """);
        write("out/preprocessed/V002.json", """
                {"file_id": "V002", "member_id": "V002", "profile_career": {"total_years": null}, "project": [
                  {"row_id": "V002:1", "start_date": {"value": "2026-06-01"}, "end_date": {"value": "2026-12-31", "ongoing": false}}],
                 "profile_job": [{"row_id": "V002:20", "level": 3, "career_months": 48},
                                 {"row_id": "V002:21", "level": 5, "career_months": 120}],
                 "member_job": [{"row_id": "V002:30", "level": 4, "career_months": null}]}
                """);
        write("out/normalized/V001.json", """
                {"file_id": "V001", "mentions": [%s, %s, %s, %s, %s, %s, %s, %s]}
                """.formatted(
                mention("V001:1", "project", "AUTO", "P1", "rule", ""),
                mention("V001:1", "role", "AUTO", "R14", "jev", ""),
                mention("V001:1", "skills", "AUTO", "S187", "jev", ""),
                mention("V001:2", "skills", "AUTO", "S187", "alias", "별칭: hr 판정 (2026)"),
                mention("V001:2", "project", "HR", "", "jev", ""),
                mention("V001:3", "project", "AUTO", "P2", "alias", "별칭: jev 판정 (2026)"),
                mention("V001:4", "project", "EXCLUDED", "", "rule", ""),
                mention("V001:9", "member_skill", "AUTO", "MS009", "rule", "")));
        // 직무 표는 두 개(profile_job, member_job)라 같은 직무가 여러 행에 나온다.
        write("out/normalized/V002.json", """
                {"file_id": "V002", "mentions": [%s, %s, %s, %s, %s, %s, %s]}
                """.formatted(
                mention("V002:1", "project", "AUTO", "P1", "jev", ""),
                mention("V002:20", "job", "AUTO", "J05", "jev", ""),
                mention("V002:30", "job", "AUTO", "J05", "rule", ""),
                mention("V002:21", "job", "AUTO", "J02", "jev", ""),
                mention("V002:20", "job_grade", "AUTO", "G3", "rule", ""),
                mention("V002:20", "skillset", "AUTO", "SS10", "jev", ""),
                mention("V002:21", "skillset", "HR", "", "jev", "")));
    }

    @Test
    void readsOnlyConfirmedDecisionsWithTheirSource() throws IOException {
        var normalized = NormalizedDecisions.readAll(ai.resolve("out/normalized"));

        assertThat(normalized.fileIds()).containsExactly("V001", "V002");
        assertThat(normalized.decisions()).extracting(Decision::source).containsExactly(
                FactSource.SOURCE_TEXT, FactSource.JEV, FactSource.JEV, FactSource.HR_CONFIRMED, FactSource.JEV,
                FactSource.SOURCE_TEXT, FactSource.JEV,
                FactSource.JEV, FactSource.SOURCE_TEXT, FactSource.JEV, FactSource.SOURCE_TEXT, FactSource.JEV);
    }

    @Test
    void collectsJobsFromBothJobTables() throws IOException {
        var graphs = new CareerGraphAssembler(StandardCatalog.read(ai.resolve("config/standard.yml")))
                .assemble(PreprocessedProfile.readAll(ai.resolve("out/preprocessed")),
                        NormalizedDecisions.readAll(ai.resolve("out/normalized")).decisions());

        var employee = graphs.get(1).employee();
        assertThat(employee.jobIds()).as("여러 행의 같은 직무는 하나").containsExactly("J02", "J05");
        assertThat(employee.jobGradeIds()).containsExactly("G3");
        assertThat(employee.skillsetIds()).as("HR 검토 대기는 넣지 않는다").containsExactly("SS10");
        assertThat(graphs.get(0).employee().jobIds()).isEmpty();
    }

    @Test
    void attachesLevelCareerAndGradeToEachSkillset() throws IOException {
        var graphs = new CareerGraphAssembler(StandardCatalog.read(ai.resolve("config/standard.yml")))
                .assemble(PreprocessedProfile.readAll(ai.resolve("out/preprocessed")),
                        NormalizedDecisions.readAll(ai.resolve("out/normalized")).decisions());

        assertThat(graphs.get(1).employee().skillsetLevels())
                .as("스킬셋이 확정된 행만 같은 행의 직무·직무등급과 함께 담는다 (V002:21은 HR 검토 대기, V002:30은 스킬셋 없음)")
                .containsExactly(new CareerGraph.SkillsetLevel("SS10", "J05", 3, 48, "G3"));
        assertThat(graphs.get(0).employee().skillsetLevels()).isEmpty();
        assertThat(graphs.get(0).skills()).extracting(CareerGraph.SkillLink::proficiency)
                .as("프로젝트 기술은 숙련도가 없고, 보유기술 표의 중은 2").containsExactly(null, 2);
    }

    @Test
    void addsNamesCertificationsAndCurrentTeam() throws IOException {
        write(MemberNames.FILE, "V001: 유경은\n");
        write("out/preprocessed/V002.json", """
                {"file_id": "V002", "member_id": "V002", "profile_career": {"total_years": null}, "project": [],
                 "assignment": [{"row_id": "V002:40", "is_current": true}, {"row_id": "V002:41", "is_current": false}]}
                """);
        write("out/normalized/V002.json", """
                {"file_id": "V002", "mentions": [%s, %s, %s, %s]}
                """.formatted(
                mention("V002:40", "team", "AUTO", "T086", "jev", ""),
                mention("V002:41", "team", "AUTO", "T010", "jev", ""),
                mention("V002:50", "cert_name", "AUTO", "CERT001", "rule", ""),
                mention("V002:51", "cert_name", "HR", "", "jev", "")));

        var graphs = new CareerGraphAssembler(StandardCatalog.read(ai.resolve("config/standard.yml")),
                MemberNames.read(ai.resolve(MemberNames.FILE)))
                .assemble(PreprocessedProfile.readAll(ai.resolve("out/preprocessed")),
                        NormalizedDecisions.readAll(ai.resolve("out/normalized")).decisions());

        assertThat(graphs.get(0).employee().name()).as("이름 목록의 이름").isEqualTo("유경은");
        var other = graphs.get(1).employee();
        assertThat(other.name()).as("목록에 없으면 구성원 ID").isEqualTo("V002");
        assertThat(other.teamIds()).as("지금 팀만").containsExactly("T086");
        assertThat(other.certificationIds()).as("HR 검토 대기는 빼고").containsExactly("CERT001");
        assertThat(MemberNames.read(ai.resolve("data/questions/none.yml"))).isEmpty();
    }

    @Test
    void assemblesOneGraphPerEmployee() throws IOException {
        CareerGraph graph = new CareerGraphAssembler(StandardCatalog.read(ai.resolve("config/standard.yml")))
                .assemble(PreprocessedProfile.readAll(ai.resolve("out/preprocessed")),
                        NormalizedDecisions.readAll(ai.resolve("out/normalized")).decisions()).get(0);

        assertThat(graph.employee().careerYears()).isEqualTo(10.5);
        assertThat(graph.participations()).extracting(p -> p.project().projectId()).containsExactly("P1", "P2");
        var first = graph.participations().get(0);
        assertThat(first.roleIds()).containsExactly("R14");
        assertThat(first.skillIds()).containsExactly("S187");
        assertThat(first.project().clients()).extracting(CareerGraph.Client::clientId).containsExactly("C02");
        var internal = graph.participations().get(1);
        assertThat(internal.project().clients()).isEmpty();
        assertThat(internal.hasPeriod()).as("종료일이 시작일보다 빠르면 기간을 비운다").isFalse();
        assertThat(graph.skills()).extracting(CareerGraph.SkillLink::origin)
                .containsExactly(SkillOrigin.PROJECT, SkillOrigin.PROFILE);
        assertThat(graph.skills().get(0).sourceRowIds()).containsExactly("V001:1", "V001:2");
    }

    @Test
    void readsOngoingAndDurationOnlyPeriods() throws IOException {
        var rows = PreprocessedProfile.readAll(ai.resolve("out/preprocessed")).get(0).projectRows();

        assertThat(rows.get(1).start()).isNull();
        assertThat(rows.get(1).durationMonths()).isEqualTo(20);
        assertThat(rows.get(3).ongoing()).isTrue();
        assertThat(rows.get(3).end()).isNull();
    }

    @Test
    void loadsAndDetectsDifferences() throws IOException {
        var normalized = NormalizedDecisions.readAll(ai.resolve("out/normalized"));
        try (var container = new Neo4jContainer(DockerImageName.parse("neo4j:5.26.32"))) {
            container.start();
            try (var driver = GraphDatabase.driver(container.getBoltUrl(),
                    AuthTokens.basic("neo4j", container.getAdminPassword()))) {
                var loader = new GraphLoader(ai);
                assertThat(loader.run(driver, normalized.decisions(), normalized.fileIds(), LOAD_DATE)).isTrue();
                assertThat(loader.run(driver, normalized.decisions(), normalized.fileIds(), LOAD_DATE)).isTrue();

                var neo4j = Neo4jClient.create(driver);
                neo4j.query("MATCH (:Employee {employeeId: 'V001'})-[r:HAS_SKILL]->(:Skill {skillId: 'S187'}) DELETE r").run();
                neo4j.query("MATCH (e:Employee {employeeId: 'V002'}), (s:Skill {skillId: 'S187'}) "
                        + "CREATE (e)-[:HAS_SKILL {origin: 'PROJECT'}]->(s)").run();
                neo4j.query("MATCH (p:Project {projectId: 'P1'})-[:FOR_CLIENT]->(c) CREATE (p)-[:FOR_CLIENT]->(c)").run();
                neo4j.query("MATCH (e:Employee {employeeId: 'V002'}) SET e.jobIds = ['J05', 'J07']").run();

                var differences = GraphLoadVerifier.compare(neo4j, GraphLoadVerifier.expected(
                        PreprocessedProfile.readAll(ai.resolve("out/preprocessed")), normalized.decisions(),
                        StandardCatalog.read(ai.resolve("config/standard.yml")), LOAD_DATE))
                        .stream().filter(c -> !c.matches()).toList();

                assertThat(differences).extracting(GraphLoadVerifier.Comparison::kind)
                        .containsExactly("HAS_SKILL", "FOR_CLIENT", "jobIds");
                // 개수는 같지만 다른 사람에게 연결된 경우
                assertThat(differences.get(0).expected()).isEqualTo(differences.get(0).actual());
                assertThat(differences.get(0).missing()).containsExactly("V001|S187|PROJECT");
                assertThat(differences.get(0).extra()).containsExactly("V002|S187|PROJECT");
                // 같은 관계가 두 번 들어간 경우
                assertThat(differences.get(1).actual()).isEqualTo(2);
                // 직원 속성의 직무가 바뀐 경우
                assertThat(differences.get(2).missing()).containsExactly("V002|J02");
                assertThat(differences.get(2).extra()).containsExactly("V002|J07");
            }
        }
    }

    @Test
    void rejectsMissingNormalizedFile() {
        assertThatThrownBy(() -> new GraphLoader(ai).run(null, List.of(), Set.of("V001"), LOAD_DATE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("파일 ID");
    }

    private static String mention(String rowId, String field, String status, String id, String by, String reason) {
        return """
                {"row_id": "%s", "source_field": "%s", "status": "%s", "standard_id": "%s", "by": "%s",
                 "reason": "%s", "confidence": 0.9}""".formatted(rowId, field, status, id, by, reason);
    }

    private void write(String path, String content) throws IOException {
        Path file = ai.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
