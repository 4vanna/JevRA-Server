package com.jevra.server.graph.load;

import com.jevra.server.graph.GraphSyncRepository;
import com.jevra.server.graph.GraphSyncService;
import com.jevra.server.graph.load.GraphLoadVerifier.Comparison;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.data.neo4j.core.transaction.Neo4jTransactionManager;

/** 파일에서 읽은 판정을 Neo4j에 적재하고 개수와 연결을 비교한다. 서버나 PostgreSQL 없이 실행한다. */
public final class GraphLoader {

    private static final int SAMPLE = 5;

    private final Path aiDirectory;

    public GraphLoader(Path aiDirectory) {
        this.aiDirectory = aiDirectory;
    }

    /** @return 적재에 모두 성공하고 비교 결과가 모두 같으면 {@code true} */
    public boolean run(Driver driver, List<Decision> decisions, Set<String> fileIds, LocalDate loadDate)
            throws IOException {
        var catalog = StandardCatalog.read(aiDirectory.resolve("config/standard.yml"));
        var profiles = PreprocessedProfile.readAll(aiDirectory.resolve("out/preprocessed"));
        requireSameFiles(profiles, fileIds);
        var names = MemberNames.read(aiDirectory.resolve(MemberNames.FILE));

        var neo4j = Neo4jClient.create(driver);
        var service = new GraphSyncService(new GraphSyncRepository(neo4j), new Neo4jTransactionManager(driver));
        var result = service.syncAll(new CareerGraphAssembler(catalog, names).assemble(profiles, decisions), loadDate);
        System.out.printf("%n적재: 성공 %d명, 실패 %d명%n", result.synced(), result.failures().size());
        result.failures().forEach((id, message) -> System.out.printf("  %s: %s%n", id, message));

        var comparisons = GraphLoadVerifier.compare(neo4j,
                GraphLoadVerifier.expected(profiles, decisions, catalog, loadDate, names));
        print(comparisons);
        return result.failures().isEmpty() && comparisons.stream().allMatch(Comparison::matches);
    }

    /** 환경 변수의 Neo4j에 연결한다. */
    static Driver connect() {
        String uri = System.getenv().getOrDefault("NEO4J_URI", "bolt://localhost:7687");
        String user = System.getenv().getOrDefault("NEO4J_USERNAME", "neo4j");
        String password = System.getenv("NEO4J_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("NEO4J_PASSWORD 환경 변수가 필요합니다.");
        }
        System.out.println("적재 대상: " + uri);
        var driver = GraphDatabase.driver(uri, AuthTokens.basic(user, password));
        driver.verifyConnectivity();
        return driver;
    }

    static Path aiDirectory(String[] args) {
        return Path.of(args.length > 0 ? args[0] : "../JevRA-AI").toAbsolutePath().normalize();
    }

    private static void requireSameFiles(List<PreprocessedProfile> profiles, Set<String> fileIds) {
        var preprocessed = profiles.stream().map(PreprocessedProfile::fileId)
                .collect(Collectors.toCollection(TreeSet::new));
        if (preprocessed.isEmpty() || !preprocessed.equals(new TreeSet<>(fileIds))) {
            throw new IllegalStateException("전처리 결과 " + preprocessed.size() + "건과 판정 " + fileIds.size()
                    + "건의 파일 ID가 다릅니다.");
        }
    }

    private static void print(List<Comparison> comparisons) {
        System.out.printf("%n%-16s %8s %8s  결과%n", "종류", "기대", "실제");
        for (var c : comparisons) {
            System.out.printf("%-16s %8d %8d  %s%n", c.kind(), c.expected(), c.actual(),
                    c.matches() ? "일치" : "다름 (빠짐 " + c.missing().size() + ", 더 들어감 " + c.extra().size() + ")");
            c.missing().stream().limit(SAMPLE).forEach(key -> System.out.println("    빠짐: " + key));
            c.extra().stream().limit(SAMPLE).forEach(key -> System.out.println("    더 들어감: " + key));
        }
    }
}
