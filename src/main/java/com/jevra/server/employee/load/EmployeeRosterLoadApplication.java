package com.jevra.server.employee.load;

import com.jevra.server.graph.load.MemberNames;
import java.nio.file.Path;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 직원 명단 적재: {@code ./gradlew loadEmployees [--args=../JevRA-AI]}.
 * 접속 정보는 백엔드와 같은 {@code SPRING_DATASOURCE_URL}, {@code PGUSER}, {@code PGPASSWORD}.
 * {@code employee} 테이블은 Flyway V4가 만들므로 서버를 한 번 띄운 DB에서 실행한다.
 */
public final class EmployeeRosterLoadApplication {

    private EmployeeRosterLoadApplication() {
    }

    public static void main(String[] args) throws Exception {
        Path aiDirectory = Path.of(args.length > 0 ? args[0] : "../JevRA-AI").toAbsolutePath().normalize();
        var ids = EmployeeRosterLoader.memberIds(aiDirectory.resolve("out/preprocessed"));
        // 그래프 적재(GraphLoadApplication)와 같은 이름 목록을 쓴다 (#134).
        var names = MemberNames.read(aiDirectory.resolve(MemberNames.FILE));

        String url = required("SPRING_DATASOURCE_URL");
        var dataSource = new DriverManagerDataSource(url, required("PGUSER"), required("PGPASSWORD"));
        System.out.println("적재 대상: " + url + " (직원 " + ids.size() + "명)");

        var loader = new EmployeeRosterLoader(JdbcClient.create(dataSource));
        var result = new TransactionTemplate(new DataSourceTransactionManager(dataSource))
                .execute(status -> loader.load(ids, names));
        System.out.println("새로 넣음 " + result.inserted().size() + "명, 이미 있음 " + result.existing().size()
                + "명 (그중 이름을 바꿈 " + result.renamed().size() + "명)");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " 환경 변수가 필요합니다.");
        }
        return value;
    }
}
