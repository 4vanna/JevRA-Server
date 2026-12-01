package com.jevra.server.graph.load;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

/** 정답지 시험 적재: {@code ./gradlew loadGraphGold}. */
final class GoldGraphLoadApplication {

    private GoldGraphLoadApplication() {
    }

    public static void main(String[] args) throws Exception {
        Path aiDirectory = GraphLoader.aiDirectory(args);
        var gold = GoldDecisions.read(aiDirectory);
        boolean ok;
        try (var driver = GraphLoader.connect()) {
            ok = new GraphLoader(aiDirectory).run(driver, gold.decisions(), gold.fileIds(),
                    LocalDate.now(ZoneId.of("Asia/Seoul")));
        }
        System.exit(ok ? 0 : 1);
    }
}
