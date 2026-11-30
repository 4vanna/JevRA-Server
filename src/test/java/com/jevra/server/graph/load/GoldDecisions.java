package com.jevra.server.graph.load;

import com.jevra.server.graph.CareerGraph.FactSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JevRA-AI 정답지를 읽는다. 평가용이므로 운영 코드에 두지 않는다. */
record GoldDecisions(Set<String> fileIds, List<Decision> decisions) {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    static GoldDecisions read(Path aiDirectory) throws IOException {
        var fileIds = new TreeSet<String>();
        var decisions = new ArrayList<Decision>();
        for (String line : Files.readAllLines(aiDirectory.resolve("data/gold/gold_normalize.jsonl"))) {
            JsonNode json = MAPPER.readTree(line);
            String fileId = json.path("file_id").asString();
            String gold = json.path("gold").asString();
            fileIds.add(fileId);
            if (!json.path("mention_id").isString() || gold.equals("EXCLUDED") || gold.startsWith("HR_REVIEW")) {
                continue;
            }
            decisions.add(new Decision(fileId, fileId + ":" + json.path("line").asInt(),
                    json.path("field").asString(), gold, FactSource.HR_CONFIRMED, 1.0));
        }
        return new GoldDecisions(fileIds, decisions);
    }
}
