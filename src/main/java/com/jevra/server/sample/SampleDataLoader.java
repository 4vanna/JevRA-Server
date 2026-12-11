package com.jevra.server.sample;

import com.jevra.server.auth.dto.SignupRequest;
import com.jevra.server.profile.GraphSyncStatus;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.profile.ProfileFileRepository;
import com.jevra.server.profile.ProfileFileService;
import com.jevra.server.review.ProfileGraphSyncService;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import jakarta.validation.Validator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 가상 직원 명단과 MD를 실제 HR 업로드 경로에 넣고 확정 경력과 그래프 반영을 확인한다. */
@Component
@Profile("sample-load")
public class SampleDataLoader {

    private static final Logger log = LoggerFactory.getLogger(SampleDataLoader.class);
    static final String HR_EMAIL = "sample-hr@sk.com";
    private final JdbcClient jdbc;
    private final ProfileFileRepository files;
    private final ProfileFileService uploads;
    private final ProfileGraphSyncService graphs;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final String password;
    private final Validator validator;
    private final TransactionTemplate transactions;

    public SampleDataLoader(JdbcClient jdbc, ProfileFileRepository files, ProfileFileService uploads,
            ProfileGraphSyncService graphs, UserRepository users, PasswordEncoder encoder,
            Validator validator, TransactionTemplate transactions, @Value("${SAMPLE_HR_PASSWORD:}") String password) {
        this.jdbc = jdbc;
        this.files = files;
        this.uploads = uploads;
        this.graphs = graphs;
        this.users = users;
        this.encoder = encoder;
        this.password = password;
        this.validator = validator;
        this.transactions = transactions;
    }

    public void load() throws IOException, InterruptedException {
        String csv = new ClassPathResource("sample-data/employees.csv").getContentAsString(StandardCharsets.UTF_8);
        List<String[]> roster = csv.lines().skip(1).map(row -> row.split(",", 2)).toList();
        if (roster.isEmpty()) {
            throw new IllegalStateException("샘플 명단이 비어 있습니다.");
        }
        long hrId = transactions.execute(status -> {
            for (String[] employee : roster) {
                int added = jdbc.sql("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING")
                        .params(employee[0], employee[1]).update();
                if (added == 0 && !employee[1].equals(jdbc.sql("SELECT display_name FROM employee WHERE id = ? FOR SHARE")
                        .param(employee[0]).query(String.class).single())) {
                    throw new IllegalStateException(employee[0] + "의 기존 이름이 샘플과 다릅니다. 별도 로컬 DB를 사용하세요.");
                }
            }
            return hrUser().id();
        });
        List<String> fileIds = new ArrayList<>();
        int uploaded = 0;
        for (String[] employee : roster) {
            String id = employee[0];
            byte[] markdown = new ClassPathResource("sample-data/" + id + ".md").getContentAsByteArray();
            var active = files.findActiveFileForMarkdown(id);
            if (active.isPresent()) {
                var file = active.get();
                if (!file.sha256().equals(ProfileFileService.markdownContentSha256(markdown))) {
                    throw new IllegalStateException(id + "에 이미 다른 활성 경력이 있습니다. 샘플용 로컬 DB를 사용하세요.");
                }
                String fileId = file.fileId();
                if (!hasFacts(fileId) || graphs.getGraphSyncStatus(fileId).status() == GraphSyncStatus.FAILED) {
                    graphs.reprojectConfirmedFile(fileId);
                }
                fileIds.add(fileId);
                continue;
            }
            try {
                fileIds.add(uploads.registerMarkdownFile(id, id + ".md", markdown, hrId).fileId());
                uploaded++;
            } catch (ProfileFileException e) {
                if (!"CLIENT_DUPLICATE_FILE".equals(e.getCode())
                        || !(e.getProperties().get("existingFileId") instanceof String existing)) {
                    throw e;
                }
                fileIds.add(existing);
            }
        }
        waitForFiles(fileIds);
        log.info("샘플 {}명 확인 (신규 업로드 {}, 기존 파일 {}), 확정 참여·보유 기술 및 Neo4j 반영 완료",
                fileIds.size(), uploaded, fileIds.size() - uploaded);
    }

    private User hrUser() {
        User user = users.findByEmail(HR_EMAIL).orElse(null);
        if (user == null) {
            if (!validator.validateValue(SignupRequest.class, "password", password).isEmpty()
                    || password.getBytes(StandardCharsets.UTF_8).length > 72) {
                throw new IllegalStateException("SAMPLE_HR_PASSWORD는 8자 이상, UTF-8 기준 72바이트 이하여야 합니다.");
            }
            try {
                return users.insert(HR_EMAIL, encoder.encode(password), "샘플 HR", Role.HR);
            } catch (DuplicateKeyException e) {
                user = users.findByEmail(HR_EMAIL).orElseThrow(() -> e);
            }
        }
        if (user.role() != Role.HR || !users.isActive(user.id())) {
            throw new IllegalStateException(HR_EMAIL + "은 활성 HR 계정이어야 합니다.");
        }
        return user;
    }

    private boolean hasFacts(String fileId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM participation WHERE source_file_id = :id AND is_active)
                   AND EXISTS (SELECT 1 FROM employee_skill WHERE source_file_id = :id AND is_active)
                """).param("id", fileId).query(Boolean.class).single();
    }

    private void waitForFiles(List<String> fileIds) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(5));
        while (Instant.now().isBefore(deadline)) {
            var states = jdbc.sql("""
                    SELECT f.id, f.status, j.graph_sync_status, COALESCE(j.failure_message, j.graph_sync_error) AS error
                    FROM profile_file f
                    JOIN LATERAL (
                        SELECT graph_sync_status, failure_message, graph_sync_error
                        FROM processing_job WHERE file_id = f.id ORDER BY attempt DESC LIMIT 1
                    ) j ON TRUE WHERE f.id IN (:ids)
                    """).param("ids", fileIds).query((rs, n) -> new State(rs.getString("id"), rs.getString("status"),
                            rs.getString("graph_sync_status"), rs.getString("error"))).list();
            int done = 0;
            for (State state : states) {
                if ("FAILED".equals(state.status()) || "REVIEW_REQUIRED".equals(state.status())
                        || "FAILED".equals(state.graph()) || "SUPERSEDED".equals(state.graph())) {
                    throw new IllegalStateException("샘플 파일 처리 실패 " + state);
                }
                if ("COMPLETED".equals(state.status()) && "SYNCED".equals(state.graph())) {
                    if (!hasFacts(state.id())) {
                        throw new IllegalStateException("샘플의 확정 참여 또는 보유 기술 누락 " + state.id());
                    }
                    done++;
                }
            }
            if (done == fileIds.size()) {
                return;
            }
            Thread.sleep(1000);
        }
        throw new IllegalStateException("샘플 경력 처리 대기 시간(5분)을 초과했습니다.");
    }

    private record State(String id, String status, String graph, String error) {}
}
