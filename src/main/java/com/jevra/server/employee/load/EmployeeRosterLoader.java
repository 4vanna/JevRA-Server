package com.jevra.server.employee.load;

import com.jevra.server.graph.load.PreprocessedProfile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 직원 명단을 PostgreSQL {@code employee}에 적재한다 (#94).
 *
 * <p>AI 전처리 결과({@code out/preprocessed/*.json})의 구성원 ID만 넣고, 표시 이름은 Neo4j와 같게 구성원 ID를 쓴다.
 * 이미 있는 직원은 건드리지 않는다: 업로드(#31)나 HR 사용자 관리(#79)가 계정 이름으로 만든 행을 덮어쓰지 않기 위해서다.
 * 직무·스킬셋 등 경력 데이터는 넣지 않는다 (확정 경력 테이블은 #65).
 */
public class EmployeeRosterLoader {

    private final JdbcClient jdbcClient;

    public EmployeeRosterLoader(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** 전처리 결과 디렉터리에서 구성원 ID를 읽는다. 중복은 하나로, 정렬해서 돌려준다. */
    public static List<String> memberIds(Path preprocessedDirectory) throws IOException {
        var ids = new TreeSet<String>();
        for (PreprocessedProfile profile : PreprocessedProfile.readAll(preprocessedDirectory)) {
            String id = profile.memberId();
            if (id == null || id.isBlank()) {
                throw new IllegalStateException("구성원 ID가 없는 전처리 결과가 있습니다: " + profile.fileId());
            }
            ids.add(id.trim());
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException("전처리 결과가 없습니다: " + preprocessedDirectory);
        }
        return List.copyOf(ids);
    }

    /** 이름 목록 없이 구성원 ID를 이름으로 넣는다. */
    public Result load(Collection<String> employeeIds) {
        return load(employeeIds, java.util.Map.of());
    }

    /**
     * 없는 직원만 넣는다. 한 트랜잭션으로 실행하는 것은 호출하는 쪽 책임이다.
     *
     * <p>이름은 {@code names}(구성원 ID → 이름)에서 찾고 없으면 구성원 ID를 쓴다. 이미 있는 직원은 이름이
     * 구성원 ID 그대로일 때만 목록의 이름으로 바꾼다. 업로드나 HR 사용자 관리가 넣은 이름은 덮어쓰지 않는다.
     */
    public Result load(Collection<String> employeeIds, java.util.Map<String, String> names) {
        var inserted = new ArrayList<String>();
        var existing = new ArrayList<String>();
        var renamed = new ArrayList<String>();
        for (String id : employeeIds) {
            String name = names.getOrDefault(id, id);
            int rows = jdbcClient.sql("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING")
                    .params(id, name)
                    .update();
            if (rows == 1) {
                inserted.add(id);
                continue;
            }
            existing.add(id);
            if (!name.equals(id) && jdbcClient.sql(
                            "UPDATE employee SET display_name = ? WHERE id = ? AND display_name = id")
                    .params(name, id)
                    .update() == 1) {
                renamed.add(id);
            }
        }
        return new Result(List.copyOf(inserted), List.copyOf(existing), List.copyOf(renamed));
    }

    /** @param renamed 이미 있던 직원 중 이름이 구성원 ID라서 목록의 이름으로 바꾼 직원 */
    public record Result(List<String> inserted, List<String> existing, List<String> renamed) {
    }
}
