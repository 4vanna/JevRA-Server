package com.jevra.server.graph.load;

import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** JevRA-AI {@code config/standard.yml}에서 프로젝트·고객사·기술 이름과 공식 관계를 읽는다. */
public final class StandardCatalog {

    private final Map<String, Project> projects = new HashMap<>();
    private final Map<String, Skill> skills = new HashMap<>();

    public static StandardCatalog read(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            Map<String, List<Map<String, Object>>> yaml =
                    new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
            return new StandardCatalog(yaml);
        }
    }

    private StandardCatalog(Map<String, List<Map<String, Object>>> yaml) {
        var clients = new HashMap<String, Client>();
        for (var row : yaml.get("client")) {
            clients.put(text(row, "id"), new Client(text(row, "id"), text(row, "client"), text(row, "group_name")));
        }
        var clientsByProject = new HashMap<String, List<Client>>();
        for (var row : yaml.get("project_client")) {
            clientsByProject.computeIfAbsent(text(row, "project_id"), id -> new ArrayList<>())
                    .add(require(clients, text(row, "client_id")));
        }
        var domainsByProject = new HashMap<String, List<String>>();
        for (var row : yaml.get("project_domain")) {
            domainsByProject.computeIfAbsent(text(row, "project_id"), id -> new ArrayList<>())
                    .add(text(row, "domain_id"));
        }
        for (var row : yaml.get("project")) {
            String id = text(row, "id");
            boolean internal = Boolean.TRUE.equals(row.get("is_internal"));
            projects.put(id, new Project(id, text(row, "name"), text(row, "business_type"),
                    (Integer) row.get("project_year"), internal,
                    domainsByProject.getOrDefault(id, List.of()),
                    // 사내 프로젝트는 고객사 관계를 만들지 않는다.
                    internal ? List.of() : clientsByProject.getOrDefault(id, List.of())));
        }
        for (var row : yaml.get("skill")) {
            skills.put(text(row, "id"), new Skill(text(row, "id"), text(row, "skill"), text(row, "kind")));
        }
        for (var row : yaml.get("member_skill")) {
            skills.put(text(row, "id"), new Skill(text(row, "id"), text(row, "skill"), text(row, "category")));
        }
    }

    public Project project(String id) {
        return require(projects, id);
    }

    public Skill skill(String id) {
        return require(skills, id);
    }

    private static <T> T require(Map<String, T> values, String id) {
        T value = values.get(id);
        if (value == null) {
            throw new IllegalArgumentException("표준 목록에 없는 ID: " + id);
        }
        return value;
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? null : value.toString();
    }
}
