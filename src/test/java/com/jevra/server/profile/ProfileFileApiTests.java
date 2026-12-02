package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileFileApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ProfileFileStorage storage;

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private String bearerFor(Role role, String employeeId) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.insert(
                role.name().toLowerCase() + "-" + suffix + "@sk.com",
                "bcrypt-hash",
                role.name() + "-" + suffix,
                role,
                employeeId
        );
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8);
    }

    @Test
    void HR_경력_MD_업로드_원본저장_버전증가_중복차단_및_실패후_재업로드를_검증한다() throws Exception {
        String empId = uniqueEmpId("EMP_");
        String hrToken = bearerFor(Role.HR, empId);

        byte[] mdV1 = ("# 구성원 " + empId + "\n\n## 프로젝트 수행이력\n| 프로젝트 | 역할 |\n| --- | --- |\n| JevRA | BE |\n")
                .getBytes(StandardCharsets.UTF_8);
        MockMultipartFile fileV1 = new MockMultipartFile("file", "career_v1.md", "text/markdown", mdV1);

        // 1) 최초 업로드 (employeeId 생략 -> 토큰 employeeId 사용) -> 202 Accepted, version=1
        MvcResult upload1 = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(fileV1)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.fileId").isNotEmpty())
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.isActive").value(false))
                .andExpect(jsonPath("$.latestJobId").isNotEmpty())
                .andExpect(jsonPath("$.graphSyncStatus").value("NOT_REQUESTED"))
                .andExpect(jsonPath("$.autoRetryCount").value(0))
                .andExpect(jsonPath("$.uploadedAt").isNotEmpty())
                .andReturn();

        String fileId1 = JsonPath.read(upload1.getResponse().getContentAsString(), "$.fileId");
        String jobId1 = JsonPath.read(upload1.getResponse().getContentAsString(), "$.latestJobId");

        // 스토리지 원본 바이트 일치 검증
        String storagePath = jdbcTemplate.queryForObject(
                "SELECT storage_path FROM profile_file WHERE id = ?",
                String.class,
                fileId1
        );
        assertThat(storage.load(storagePath)).isEqualTo(mdV1);

        // processing_job 레코드 검증
        Integer jobAttempt = jdbcTemplate.queryForObject(
                "SELECT attempt FROM processing_job WHERE id = ?",
                Integer.class,
                jobId1
        );
        assertThat(jobAttempt).isEqualTo(1);

        // 2) 동일 내용 재업로드 -> 409 CLIENT_DUPLICATE_FILE + existingFileId
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "same_again.md", "text/markdown", mdV1))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLIENT_DUPLICATE_FILE"))
                .andExpect(jsonPath("$.existingFileId").value(fileId1));

        // 3) 다른 내용 업로드 -> version=2
        byte[] mdV2 = ("# 구성원 " + empId + "\n\n## 프로젝트 수행이력\n| 프로젝트 | 역할 |\n| --- | --- |\n| JevRA v2 | AA |\n")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "career_v2.md", "text/markdown", mdV2))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("QUEUED"));

        // 4) 기존 v1 파일이 FAILED 상태로 바뀌면 동일 내용 재업로드 허용 (부분 유니크 인덱스 검증)
        jdbcTemplate.update("UPDATE profile_file SET status = 'FAILED' WHERE id = ?", fileId1);
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "retry_v1.md", "text/markdown", mdV1))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(3));
    }

    @Test
    void 업로드_검증_크기초과_413_확장자_415_UTF8_400_미연결_400_권한_403을_반환한다() throws Exception {
        String empId = uniqueEmpId("VAL_");
        String hrToken = bearerFor(Role.HR, empId);
        String hrNoEmpToken = bearerFor(Role.HR, null);
        String employeeToken = bearerFor(Role.EMPLOYEE, uniqueEmpId("E_"));
        String teamLeadToken = bearerFor(Role.TEAM_LEAD, uniqueEmpId("TL_"));
        String pmToken = bearerFor(Role.PM, uniqueEmpId("PM_"));

        byte[] validMd = "# 경력기술서\n내용".getBytes(StandardCharsets.UTF_8);

        // 1) HR 외 역할 업로드 시도 -> 403
        for (String token : List.of(employeeToken, teamLeadToken, pmToken)) {
            mockMvc.perform(multipart("/api/v1/profile-files")
                            .file(new MockMultipartFile("file", "career.md", "text/markdown", validMd))
                            .header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isForbidden());
        }

        // 2) employeeId 미전달 & 토큰 미연결 -> 400 USER_EMPLOYEE_NOT_LINKED
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "career.md", "text/markdown", validMd))
                        .header(HttpHeaders.AUTHORIZATION, hrNoEmpToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));

        // 3) 1MiB 초과 -> 413 PAYLOAD_TOO_LARGE
        byte[] oversized = new byte[(int) ProfileFileService.MAX_FILE_SIZE_BYTES + 1];
        java.util.Arrays.fill(oversized, (byte) 'a');
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "huge.md", "text/markdown", oversized))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // 4) .md 외 확장자 -> 415 UNSUPPORTED_MEDIA_TYPE
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "career.txt", "text/plain", validMd))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        // 5) .md 확장자지만 비텍스트 Content-Type -> 415 UNSUPPORTED_MEDIA_TYPE
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "career.md", "application/pdf", validMd))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        // 6) 잘못된 UTF-8 바이트 -> 400 INVALID_UTF8_ENCODING
        byte[] invalidUtf8 = new byte[]{(byte) 0xFF, (byte) 0xFE, 0x41, 0x42};
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "broken.md", "text/markdown", invalidUtf8))
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_UTF8_ENCODING"));

        // 7) 명단에도 계정에도 없는 employeeId(오타 등) -> 404 EMPLOYEE_NOT_FOUND, 직원·파일 행을 만들지 않음
        String unknownEmpId = uniqueEmpId("TYPO_");
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile("file", "career.md", "text/markdown", validMd))
                        .param("employeeId", unknownEmpId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_NOT_FOUND"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM employee WHERE id = ?", Integer.class, unknownEmpId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM profile_file WHERE employee_id = ?", Integer.class, unknownEmpId)).isZero();

        // 8) file 파트 누락 -> 400, 누락된 항목 이름을 알려 줌
        mockMvc.perform(multipart("/api/v1/profile-files")
                        .param("employeeId", empId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value("필수 업로드 항목이 누락되었습니다: file"));

        // 9) 업로드와 무관한 API의 필수 파라미터 누락 -> 그 파라미터 이름을 알려 줌 (file 누락이라고 하지 않음)
        mockMvc.perform(get("/api/v1/standard-entities")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value("필수 요청 파라미터가 누락되었습니다: type"));
    }

    @Test
    void 역할별_목록_조회_스코프와_단건_상태_폴링_및_실패_응답을_검증한다() throws Exception {
        String hrToken = bearerFor(Role.HR, null);
        String pmToken = bearerFor(Role.PM, null);

        String leadEmpId = uniqueEmpId("LEAD_");
        String memberEmpId = uniqueEmpId("MEM_");
        String formerMemberEmpId = uniqueEmpId("OLD_");
        String otherEmpId = uniqueEmpId("OTH_");

        String leadToken = bearerFor(Role.TEAM_LEAD, leadEmpId);
        String memberToken = bearerFor(Role.EMPLOYEE, memberEmpId);

        // 계정이 없는 두 사람은 직원 명단에 먼저 있어야 업로드할 수 있다
        for (String id : List.of(formerMemberEmpId, otherEmpId)) {
            jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", id, id);
        }

        // HR이 4명의 경력 파일 업로드
        String leadFileId = uploadFor(hrToken, leadEmpId, "# 팀장 경력 " + leadEmpId);
        String memberFileId = uploadFor(hrToken, memberEmpId, "# 팀원 경력 " + memberEmpId);
        String formerFileId = uploadFor(hrToken, formerMemberEmpId, "# 과거팀원 경력 " + formerMemberEmpId);
        String otherFileId = uploadFor(hrToken, otherEmpId, "# 타팀원 경력 " + otherEmpId);

        // 팀(T9xx) 생성 및 팀장·소속 설정 (현재 활성 소속 memberEmpId + 과거 소속 formerMemberEmpId)
        String teamId = "T9" + Math.abs(UUID.randomUUID().hashCode() % 90000 + 10000);
        jdbcTemplate.update(
                "INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)",
                teamId, "검증팀-" + teamId, leadEmpId
        );
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_active)
                VALUES (?, ?, ?, DATE '2025-01-01', TRUE, TRUE)
                """, "om-" + UUID.randomUUID(), memberEmpId, teamId);
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, end_date, is_current, is_active)
                VALUES (?, ?, ?, DATE '2023-01-01', DATE '2024-12-31', FALSE, TRUE)
                """, "om-" + UUID.randomUUID(), formerMemberEmpId, teamId);

        // 1) HR·PM은 모두 단건 조회 가능
        mockMvc.perform(get("/api/v1/profile-files/" + otherFileId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(otherFileId))
                .andExpect(jsonPath("$.employeeId").value(otherEmpId))
                .andExpect(jsonPath("$.summary.autoConfirmed").isNumber())
                .andExpect(jsonPath("$.summary.reviewRequired").isNumber())
                .andExpect(jsonPath("$.graphSync.status").value("NOT_REQUESTED"))
                .andExpect(jsonPath("$.failure").doesNotExist());

        mockMvc.perform(get("/api/v1/profile-files/" + otherFileId)
                        .header(HttpHeaders.AUTHORIZATION, pmToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(otherFileId));

        // 2) TEAM_LEAD 목록 조회 -> 담당 팀원(memberEmpId) + 본인(leadEmpId)만 노출 (과거 팀원·타 팀원 제외)
        MvcResult leadList = mockMvc.perform(get("/api/v1/profile-files")
                        .header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn();
        List<String> leadVisibleFileIds = JsonPath.read(leadList.getResponse().getContentAsString(), "$.items[*].fileId");
        assertThat(leadVisibleFileIds).containsExactlyInAnyOrder(leadFileId, memberFileId);

        // TEAM_LEAD 단건 조회: 담당 팀원은 200, 타 팀원·과거 팀원은 403
        mockMvc.perform(get("/api/v1/profile-files/" + memberFileId)
                        .header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/profile-files/" + otherFileId)
                        .header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        mockMvc.perform(get("/api/v1/profile-files/" + formerFileId)
                        .header(HttpHeaders.AUTHORIZATION, leadToken))
                .andExpect(status().isForbidden());

        // 3) EMPLOYEE 목록 조회 -> 본인 파일만 노출, 타인 단건 조회 -> 403
        mockMvc.perform(get("/api/v1/profile-files")
                        .header(HttpHeaders.AUTHORIZATION, memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].fileId").value(memberFileId));

        mockMvc.perform(get("/api/v1/profile-files/" + leadFileId)
                        .header(HttpHeaders.AUTHORIZATION, memberToken))
                .andExpect(status().isForbidden());

        // 4) FAILED 상태 + autoRetryCount + failure 상세 응답(200 OK) 검증
        jdbcTemplate.update("UPDATE profile_file SET status = 'FAILED' WHERE id = ?", memberFileId);
        jdbcTemplate.update("""
                UPDATE processing_job
                SET status = 'FAILED',
                    auto_retry_count = 1,
                    failure_stage = 'PARSE',
                    failure_code = 'MD_TABLE_INVALID',
                    failure_message = '경력 표 형식을 해석할 수 없습니다.',
                    failure_retryable = FALSE,
                    started_at = NOW() - INTERVAL '5 seconds',
                    finished_at = NOW()
                WHERE file_id = ?
                """, memberFileId);

        mockMvc.perform(get("/api/v1/profile-files/" + memberFileId)
                        .header(HttpHeaders.AUTHORIZATION, memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.autoRetryCount").value(1))
                .andExpect(jsonPath("$.failure.stage").value("PARSE"))
                .andExpect(jsonPath("$.failure.code").value("MD_TABLE_INVALID"))
                .andExpect(jsonPath("$.failure.message").value("경력 표 형식을 해석할 수 없습니다."))
                .andExpect(jsonPath("$.failure.retryable").value(false))
                .andExpect(jsonPath("$.graphSync.updatedAt").isNotEmpty());

        // 5) status 필터 & 없는 fileId 404 검증
        mockMvc.perform(get("/api/v1/profile-files")
                        .param("employeeId", memberEmpId)
                        .param("status", "FAILED")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].autoRetryCount").value(1));

        mockMvc.perform(get("/api/v1/profile-files/file-does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_FILE_NOT_FOUND"));
    }

    private String uploadFor(String hrToken, String employeeId, String markdown) throws Exception {
        MvcResult result = mockMvc.perform(multipart("/api/v1/profile-files")
                        .file(new MockMultipartFile(
                                "file",
                                employeeId + ".md",
                                "text/markdown",
                                markdown.getBytes(StandardCharsets.UTF_8)
                        ))
                        .param("employeeId", employeeId)
                        .header(HttpHeaders.AUTHORIZATION, hrToken))
                .andExpect(status().isAccepted())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.fileId");
    }
}
