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

/** JevRA-AI 정규화 결과({@code out/normalized/*.json})에서 자동 확정(AUTO)된 판정만 읽는다. */
public final class NormalizedDecisions {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private NormalizedDecisions() {
    }

    /** @param fileIds 정규화 결과가 있는 파일 ID (전처리 결과와 짝이 맞는지 확인용) */
    public record Result(Set<String> fileIds, List<Decision> decisions) {
    }

    public static Result readAll(Path directory) throws IOException {
        var fileIds = new TreeSet<String>();
        var decisions = new ArrayList<Decision>();
        for (Path file : PreprocessedProfile.jsonFiles(directory)) {
            JsonNode json = MAPPER.readTree(Files.readString(file));
            String fileId = json.path("file_id").asString();
            fileIds.add(fileId);
            for (JsonNode mention : json.path("mentions")) {
                if ("AUTO".equals(mention.path("status").asString())) {
                    decisions.add(new Decision(fileId, mention.path("row_id").asString(),
                            mention.path("source_field").asString(), mention.path("standard_id").asString(),
                            source(mention), mention.path("confidence").asDouble()));
                }
            }
        }
        return new Result(fileIds, decisions);
    }

    /** 별칭은 원래 누가 판정했는지(reason의 "별칭: hr 판정" / "별칭: jev 판정")를 따른다. */
    private static FactSource source(JsonNode mention) {
        String by = mention.path("by").asString();
        if ("rule".equals(by)) {
            return FactSource.SOURCE_TEXT;
        }
        boolean hrAlias = "alias".equals(by) && mention.path("reason").asString("").startsWith("별칭: hr");
        return hrAlias ? FactSource.HR_CONFIRMED : FactSource.JEV;
    }
}
