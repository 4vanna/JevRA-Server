package com.jevra.server.employee.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.TestcontainersConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class EmployeeRosterLoaderTests {

    @Autowired
    JdbcClient jdbcClient;

    @TempDir
    Path preprocessed;

    @Test
    void 전처리_결과의_구성원_ID를_정렬해_중복없이_읽는다() throws Exception {
        profile("V002.json", "V002");
        profile("V001.json", "V001");
        profile("V001-again.json", " V001 ");
        Files.writeString(preprocessed.resolve("notes.txt"), "json이 아니면 무시");

        assertThat(EmployeeRosterLoader.memberIds(preprocessed)).containsExactly("V001", "V002");
    }

    @Test
    void 구성원_ID가_없거나_결과가_비면_적재하지_않는다() throws Exception {
        assertThatThrownBy(() -> EmployeeRosterLoader.memberIds(preprocessed))
                .hasMessageContaining("전처리 결과가 없습니다");

        Files.writeString(preprocessed.resolve("X.json"), "{\"file_id\": \"X\", \"member_id\": \"\"}");
        assertThatThrownBy(() -> EmployeeRosterLoader.memberIds(preprocessed))
                .hasMessageContaining("구성원 ID가 없는");
    }

    @Test
    void 없는_직원만_넣고_다시_실행해도_그대로이며_기존_이름은_덮어쓰지_않는다() {
        String prefix = "RS" + UUID.randomUUID().toString().substring(0, 6);
        String existing = prefix + "-1";
        String fresh = prefix + "-2";
        // 업로드나 HR 사용자 관리가 계정 이름으로 먼저 만든 직원
        jdbcClient.sql("INSERT INTO employee (id, display_name) VALUES (?, ?)").params(existing, "홍길동").update();
        var loader = new EmployeeRosterLoader(jdbcClient);

        var first = loader.load(List.of(existing, fresh));
        var again = loader.load(List.of(existing, fresh));

        assertThat(first.inserted()).containsExactly(fresh);
        assertThat(first.existing()).containsExactly(existing);
        assertThat(again.inserted()).isEmpty();
        assertThat(again.existing()).containsExactly(existing, fresh);
        assertThat(displayName(existing)).isEqualTo("홍길동");
        assertThat(displayName(fresh)).isEqualTo(fresh);         // 표시 이름은 Neo4j와 같은 구성원 ID
    }

    private void profile(String fileName, String memberId) throws Exception {
        Files.writeString(preprocessed.resolve(fileName),
                "{\"file_id\": \"%s\", \"member_id\": \"%s\", \"project\": []}".formatted(fileName, memberId));
    }

    private String displayName(String id) {
        return jdbcClient.sql("SELECT display_name FROM employee WHERE id = ?").param(id).query(String.class).single();
    }
}
