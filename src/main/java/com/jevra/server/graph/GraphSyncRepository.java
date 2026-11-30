package com.jevra.server.graph;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;

/** 쓰기용 Cypher 파일을 실행한다. 조회는 {@code GraphSearchRepository}가 맡는다. */
@Repository
public class GraphSyncRepository {

    public enum Command {
        CONSTRAINTS("graph-constraints.cypher"),
        UPSERT_EMPLOYEE("graph-upsert-employee.cypher"),
        CLEAR_EMPLOYEE("graph-clear-employee.cypher"),
        UPSERT_PARTICIPATIONS("graph-upsert-participations.cypher"),
        UPSERT_SKILLS("graph-upsert-skills.cypher"),
        UPSERT_CLIENTS("graph-upsert-clients.cypher"),
        CLEAR_WORKED_WITH("graph-clear-worked-with.cypher"),
        REBUILD_WORKED_WITH("graph-rebuild-worked-with.cypher");

        private final String filename;

        Command(String filename) {
            this.filename = filename;
        }
    }

    private final Neo4jClient neo4j;
    private final Map<Command, String> templates = new EnumMap<>(Command.class);

    public GraphSyncRepository(Neo4jClient neo4j) {
        this.neo4j = neo4j;
        for (Command command : Command.values()) {
            try {
                templates.put(command, new ClassPathResource("cypher/" + command.filename)
                        .getContentAsString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to load Cypher template " + command.filename, e);
            }
        }
    }

    public void execute(Command command, Map<String, Object> parameters) {
        neo4j.query(templates.get(command)).bindAll(parameters).run();
    }

    /** 제약은 한 번에 하나씩, 데이터 쓰기와 다른 트랜잭션에서 만들어야 한다. */
    public void createConstraints() {
        Arrays.stream(templates.get(Command.CONSTRAINTS).split(";"))
                .map(String::strip)
                .filter(statement -> !statement.isEmpty())
                .forEach(statement -> neo4j.query(statement).run());
    }
}
