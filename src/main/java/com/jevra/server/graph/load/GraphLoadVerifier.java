package com.jevra.server.graph.load;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.data.neo4j.core.Neo4jClient;

/**
 * 들어가야 할 노드·관계를 입력에서 따로 계산해 Neo4j에 실제로 들어간 것과 비교한다.
 *
 * <p>적재 코드의 실수가 기대값에도 섞이지 않도록 {@code CareerGraph}와 쓰기용 Cypher를 쓰지 않는다.
 */
public final class GraphLoadVerifier {

    /** 정규화 판정의 원문 칸 → 직원 노드 속성. */
    private static final Map<String, String> EMPLOYEE_PROPERTIES = new LinkedHashMap<>();

    static {
        EMPLOYEE_PROPERTIES.put("job", "jobIds");
        EMPLOYEE_PROPERTIES.put("job_grade", "jobGradeIds");
        EMPLOYEE_PROPERTIES.put("skillset", "skillsetIds");
        EMPLOYEE_PROPERTIES.put("cert_name", "certificationIds");
        // 팀은 지금 팀(is_current) 행만 넣는다.
        EMPLOYEE_PROPERTIES.put("team", "teamIds");
    }

    private static final Map<String, String> ACTUAL_QUERIES = new LinkedHashMap<>();

    static {
        ACTUAL_QUERIES.put("Employee", "MATCH (n:Employee) RETURN n.employeeId AS key");
        ACTUAL_QUERIES.put("name", "MATCH (n:Employee) RETURN n.employeeId + '|' + n.name AS key");
        ACTUAL_QUERIES.put("Project", "MATCH (n:Project) RETURN n.projectId AS key");
        ACTUAL_QUERIES.put("Client", "MATCH (n:Client) RETURN n.clientId AS key");
        ACTUAL_QUERIES.put("Skill", "MATCH (n:Skill) RETURN n.skillId AS key");
        ACTUAL_QUERIES.put("PARTICIPATED_IN", "MATCH (a:Employee)-[r:PARTICIPATED_IN]->(b:Project) "
                + "RETURN a.employeeId + '|' + b.projectId + '|' + r.sourceRowId AS key");
        ACTUAL_QUERIES.put("HAS_SKILL", "MATCH (a:Employee)-[r:HAS_SKILL]->(b:Skill) "
                + "RETURN a.employeeId + '|' + b.skillId + '|' + r.origin AS key");
        ACTUAL_QUERIES.put("FOR_CLIENT", "MATCH (a:Project)-[:FOR_CLIENT]->(b:Client) "
                + "RETURN a.projectId + '|' + b.clientId AS key");
        ACTUAL_QUERIES.put("WORKED_WITH", "MATCH (a:Employee)-[:WORKED_WITH]->(b:Employee) "
                + "RETURN a.employeeId + '|' + b.employeeId AS key");
        // 직무·직무등급·스킬셋은 직원 노드의 목록 속성이다.
        EMPLOYEE_PROPERTIES.forEach((field, property) -> ACTUAL_QUERIES.put(property,
                "MATCH (e:Employee) UNWIND coalesce(e." + property + ", []) AS id RETURN e.employeeId + '|' + id AS key"));
    }

    /** 종류 하나의 비교 결과. {@code actual}은 중복까지 센 개수다. */
    public record Comparison(String kind, int expected, int actual, Set<String> missing, Set<String> extra) {
        public boolean matches() {
            return expected == actual && missing.isEmpty() && extra.isEmpty();
        }
    }

    private record Stay(String employeeId, LocalDate start, LocalDate end) {
    }

    private GraphLoadVerifier() {
    }

    public static List<Comparison> compare(Neo4jClient neo4j, Map<String, Set<String>> expected) {
        var result = new ArrayList<Comparison>();
        ACTUAL_QUERIES.forEach((kind, query) -> {
            Collection<String> actual = neo4j.query(query).fetchAs(String.class).all();
            var missing = new TreeSet<>(expected.get(kind));
            missing.removeAll(Set.copyOf(actual));
            var extra = new TreeSet<>(actual);
            extra.removeAll(expected.get(kind));
            result.add(new Comparison(kind, expected.get(kind).size(), actual.size(), missing, extra));
        });
        return result;
    }

    public static Map<String, Set<String>> expected(List<PreprocessedProfile> profiles, List<Decision> decisions,
                                                    StandardCatalog catalog, LocalDate loadDate) {
        return expected(profiles, decisions, catalog, loadDate, Map.of());
    }

    /** @param names 구성원 ID → 이름. 없는 구성원은 구성원 ID가 이름이다. */
    public static Map<String, Set<String>> expected(List<PreprocessedProfile> profiles, List<Decision> decisions,
                                                    StandardCatalog catalog, LocalDate loadDate,
                                                    Map<String, String> names) {
        var result = new HashMap<String, Set<String>>();
        ACTUAL_QUERIES.keySet().forEach(kind -> result.put(kind, new TreeSet<>()));

        var members = new HashMap<String, String>();
        var rows = new HashMap<String, PreprocessedProfile.Row>();
        var currentAssignments = new java.util.HashSet<String>();
        for (var profile : profiles) {
            result.get("Employee").add(profile.memberId());
            result.get("name").add(profile.memberId() + "|"
                    + names.getOrDefault(profile.memberId(), profile.memberId()));
            members.put(profile.fileId(), profile.memberId());
            profile.projectRows().forEach(row -> rows.put(row.rowId(), row));
            currentAssignments.addAll(profile.currentAssignmentRowIds());
        }

        var staysByProject = new HashMap<String, List<Stay>>();
        for (var decision : decisions) {
            String employeeId = members.get(decision.fileId());
            String id = decision.standardId();
            switch (decision.field()) {
                case "project" -> {
                    result.get("Project").add(id);
                    result.get("PARTICIPATED_IN").add(employeeId + "|" + id + "|" + decision.rowId());
                    for (var client : catalog.project(id).clients()) {
                        result.get("Client").add(client.clientId());
                        result.get("FOR_CLIENT").add(id + "|" + client.clientId());
                    }
                    var row = rows.get(decision.rowId());
                    LocalDate end = row.ongoing() ? loadDate : row.end();
                    if (row.start() != null && end != null) {
                        staysByProject.computeIfAbsent(id, key -> new ArrayList<>())
                                .add(new Stay(employeeId, row.start(), end));
                    }
                }
                case "skills" -> {
                    result.get("Skill").add(id);
                    result.get("HAS_SKILL").add(employeeId + "|" + id + "|PROJECT");
                }
                case "member_skill" -> {
                    result.get("Skill").add(id);
                    result.get("HAS_SKILL").add(employeeId + "|" + id + "|PROFILE");
                }
                case "job", "job_grade", "skillset", "cert_name" ->
                        result.get(EMPLOYEE_PROPERTIES.get(decision.field())).add(employeeId + "|" + id);
                case "team" -> {
                    if (currentAssignments.contains(decision.rowId())) {
                        result.get("teamIds").add(employeeId + "|" + id);
                    }
                }
                default -> {
                    // 역할은 관계 속성, 나머지 칸은 그래프에 넣지 않는다.
                }
            }
        }
        staysByProject.values().forEach(stays -> addWorkedWith(stays, result.get("WORKED_WITH")));
        return result;
    }

    private static void addWorkedWith(List<Stay> stays, Set<String> pairs) {
        for (Stay a : stays) {
            for (Stay b : stays) {
                if (a.employeeId().compareTo(b.employeeId()) >= 0) {
                    continue;
                }
                LocalDate start = a.start().isAfter(b.start()) ? a.start() : b.start();
                LocalDate end = a.end().isBefore(b.end()) ? a.end() : b.end();
                if (ChronoUnit.DAYS.between(start, end) + 1 >= 30) {
                    pairs.add(a.employeeId() + "|" + b.employeeId());
                }
            }
        }
    }
}
