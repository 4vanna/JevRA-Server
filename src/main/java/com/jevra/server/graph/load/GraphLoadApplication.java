package com.jevra.server.graph.load;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

/** 실제 정규화 결과 적재: {@code ./gradlew loadGraph}. */
public final class GraphLoadApplication {

    private GraphLoadApplication() {
    }

    public static void main(String[] args) throws Exception {
        Path aiDirectory = GraphLoader.aiDirectory(args);
        var normalized = NormalizedDecisions.readAll(aiDirectory.resolve("out/normalized"));
        boolean ok;
        try (var driver = GraphLoader.connect()) {
            ok = new GraphLoader(aiDirectory).run(driver, normalized.decisions(), normalized.fileIds(),
                    LocalDate.now(ZoneId.of("Asia/Seoul")));
        }
        System.exit(ok ? 0 : 1);
    }
}
