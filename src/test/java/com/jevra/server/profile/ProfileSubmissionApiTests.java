package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * #80 (JEV-156) 통합 검증:
 * <ul>
 *   <li>API-053 {@code GET /api/v1/profiles/me/latest-markdown} (SUBMISSION > APPROVED > NONE 우선순위)</li>
 *   <li>API-054 {@code POST /api/v1/profile-submissions} (줄바꿈 정규화·SHA-256, 409 중복/승인본 동일, 보완요청 재제출 체인, 413)</li>
 *   <li>API-055 {@code GET /api/v1/profile-submissions/me} (목록·필터·페이지네이션·반영 상태 매핑)</li>
 *   <li>API-056 {@code GET /api/v1/profile-submissions/{submissionId}} (본인 상세, 타인 403, 없음 404, 미연결 계정 400)</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProfileSubmissionApiTests {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AccessTokenIssuer accessTokenIssuer;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ProfileFileStorage storage;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    ProfileFileService profileFileService;

    @Test
    void 최신_MD_조회_우선순위_NONE_APPROVED_SUBMISSION과_미연결계정_400을_검증한다() throws Exception {
        // employeeId가 없는 계정은 API-053~056 모두 400 USER_EMPLOYEE_NOT_LINKED
        User unlinked = createUser(Role.EMPLOYEE, null, "미연결사용자");
        String unlinkedToken = bearer(unlinked);

        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, unlinkedToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));

        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, unlinkedToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody("# 경력")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));

        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .header(HttpHeaders.AUTHORIZATION, unlinkedToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));

        mockMvc.perform(get("/api/v1/profile-submissions/sub-any")
                        .header(HttpHeaders.AUTHORIZATION, unlinkedToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("USER_EMPLOYEE_NOT_LINKED"));

        // 신규 구성원: 제출 건·활성 파일 모두 없음 -> source=NONE, markdown=null
        String empId = uniqueEmpId("SUB_LATEST_");
        User employee = createUser(Role.EMPLOYEE, empId, "김구성");
        String token = bearer(employee);

        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.source").value("NONE"))
                .andExpect(jsonPath("$.submissionId").isEmpty())
                .andExpect(jsonPath("$.submissionStatus").isEmpty())
                .andExpect(jsonPath("$.fileId").isEmpty())
                .andExpect(jsonPath("$.sha256").isEmpty())
                .andExpect(jsonPath("$.markdown").isEmpty())
                .andExpect(jsonPath("$.updatedAt").isEmpty());

        // 활성 승인본(profile_file is_active=true) 존재 -> source=APPROVED, S3 원본 반환
        String approvedMd = "# 승인본 경력 " + empId + "\n\n- 프로젝트 A\n";
        String approvedFileId = seedProfileFile(empId, employee.id(), 1, "COMPLETED", true, approvedMd);

        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.source").value("APPROVED"))
                .andExpect(jsonPath("$.submissionId").isEmpty())
                .andExpect(jsonPath("$.submissionStatus").isEmpty())
                .andExpect(jsonPath("$.fileId").value(approvedFileId))
                .andExpect(jsonPath("$.sha256").value(sha256(approvedMd)))
                .andExpect(jsonPath("$.markdown").value(approvedMd))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        // CRLF 포함 본문 제출 -> \n 정규화 저장 및 SHA-256 일치, 최신 MD는 SUBMISSION 우선 반환
        String submittedCrlf = "# 수정본 경력 " + empId + "\r\n\r\n- 프로젝트 B\r\n";
        String expectedLf = "# 수정본 경력 " + empId + "\n\n- 프로젝트 B\n";
        String expectedHash = sha256(expectedLf);

        MvcResult created = mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(submittedCrlf)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.submissionId").isNotEmpty())
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.previousSubmissionId").isEmpty())
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.sha256").value(expectedHash))
                .andExpect(jsonPath("$.submittedAt").isNotEmpty())
                .andReturn();
        String submissionId = JsonPath.read(created.getResponse().getContentAsString(), "$.submissionId");

        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("SUBMISSION"))
                .andExpect(jsonPath("$.submissionId").value(submissionId))
                .andExpect(jsonPath("$.submissionStatus").value("SUBMITTED"))
                .andExpect(jsonPath("$.fileId").isEmpty())
                .andExpect(jsonPath("$.sha256").value(expectedHash))
                .andExpect(jsonPath("$.markdown").value(expectedLf));

        // 보완 요청(REVISION_REQUESTED) 상태에서도 여전히 제출본 우선 반환
        jdbcTemplate.update(
                "UPDATE profile_submission SET status = 'REVISION_REQUESTED', revision_reason = '보완 필요' WHERE id = ?",
                submissionId
        );
        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("SUBMISSION"))
                .andExpect(jsonPath("$.submissionId").value(submissionId))
                .andExpect(jsonPath("$.submissionStatus").value("REVISION_REQUESTED"))
                .andExpect(jsonPath("$.markdown").value(expectedLf));

        // HR 전송 완료(APPROVED_TO_HR) 후 진행 중 제출 건이 없어지면 다시 활성 승인본(APPROVED) 반환
        jdbcTemplate.update("UPDATE profile_submission SET status = 'APPROVED_TO_HR' WHERE id = ?", submissionId);
        mockMvc.perform(get("/api/v1/profiles/me/latest-markdown")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("APPROVED"))
                .andExpect(jsonPath("$.fileId").value(approvedFileId))
                .andExpect(jsonPath("$.markdown").value(approvedMd));
    }

    @Test
    void 중복_제출_409_승인본_동일내용_409_실패파일은_허용_및_입력검증_400_413을_검증한다() throws Exception {
        String empId = uniqueEmpId("SUB_VAL_");
        User employee = createUser(Role.EMPLOYEE, empId, "이검증");
        String token = bearer(employee);

        // 공백 본문 -> 400
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody("   \r\n  ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // NUL 문자 포함 -> 400 INVALID_UTF8_ENCODING
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody("# 제목\u0000내용")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_UTF8_ENCODING"));

        // UTF-8 1MiB 초과 -> 413 PAYLOAD_TOO_LARGE
        String oversized = "a".repeat((int) ProfileFileService.MAX_FILE_SIZE_BYTES + 1);
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(oversized)))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // 기존 승인본(COMPLETED)과 줄바꿈 정규화 후 SHA-256이 같으면 409 SUBMISSION_IDENTICAL_TO_APPROVED
        String approvedMd = "# 기존 승인본 " + empId + "\n내용 1\n";
        String approvedFileId = seedProfileFile(empId, employee.id(), 1, "COMPLETED", true, approvedMd);

        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(approvedMd.replace("\n", "\r\n"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_IDENTICAL_TO_APPROVED"))
                .andExpect(jsonPath("$.existingFileId").value(approvedFileId));

        // 실패(FAILED)한 profile_file과 같은 내용은 uq_profile_file_employee_sha256 대상이 아니므로 제출 허용
        String failedMd = "# 실패했던 경력 " + empId + "\n";
        seedProfileFile(empId, employee.id(), 2, "FAILED", false, failedMd);

        MvcResult firstSubmit = mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(failedMd)))
                .andExpect(status().isCreated())
                .andReturn();
        String pendingId = JsonPath.read(firstSubmit.getResponse().getContentAsString(), "$.submissionId");

        // SUBMITTED 상태가 이미 있으면 409 SUBMISSION_ALREADY_PENDING (existingSubmissionId 포함)
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody("# 또 다른 경력 " + empId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_ALREADY_PENDING"))
                .andExpect(jsonPath("$.existingSubmissionId").value(pendingId));
    }

    @Test
    void 보완요청_후_재제출_체인과_내_제출_목록_상세_권한을_검증한다() throws Exception {
        String empId = uniqueEmpId("SUB_RESUB_");
        String otherEmpId = uniqueEmpId("SUB_OTHER_");
        User employee = createUser(Role.EMPLOYEE, empId, "박재제출");
        User otherEmployee = createUser(Role.EMPLOYEE, otherEmpId, "타인");
        User teamLead = createUser(Role.TEAM_LEAD, uniqueEmpId("SUB_LEAD_"), "최팀장");

        String token = bearer(employee);
        String otherToken = bearer(otherEmployee);

        // 1차 제출
        String v1Md = "# 1차 제출 경력 " + empId + "\n";
        MvcResult v1Res = mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(v1Md)))
                .andExpect(status().isCreated())
                .andReturn();
        String sub1Id = JsonPath.read(v1Res.getResponse().getContentAsString(), "$.submissionId");

        // 팀장이 보완 요청한 상태 시뮬레이션
        String revisionReason = "2025년 프로젝트 참여 기간이 누락되어 있습니다.";
        jdbcTemplate.update("""
                UPDATE profile_submission
                SET status = 'REVISION_REQUESTED',
                    revision_reason = ?,
                    reviewed_by_user_id = ?,
                    reviewed_at = NOW(),
                    updated_at = NOW()
                WHERE id = ?
                """, revisionReason, teamLead.id(), sub1Id);

        // 2차 재제출 -> 1차 건은 RESUBMITTED로 닫히고 previousSubmissionId로 연결
        String v2Md = "# 2차 보완 제출 경력 " + empId + "\n- 2025.01~2025.12 JevRA\n";
        MvcResult v2Res = mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(v2Md)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.previousSubmissionId").value(sub1Id))
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andReturn();
        String sub2Id = JsonPath.read(v2Res.getResponse().getContentAsString(), "$.submissionId");

        // API-055: 내 제출 목록 (최신순: sub2 -> sub1)
        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].submissionId").value(sub2Id))
                .andExpect(jsonPath("$.items[0].status").value("SUBMITTED"))
                .andExpect(jsonPath("$.items[0].approvedAt").isEmpty())
                .andExpect(jsonPath("$.items[0].reflectionStatus").value("NOT_STARTED"))
                .andExpect(jsonPath("$.items[1].submissionId").value(sub1Id))
                .andExpect(jsonPath("$.items[1].status").value("RESUBMITTED"))
                .andExpect(jsonPath("$.items[1].revisionReason").value(revisionReason))
                .andExpect(jsonPath("$.items[1].approvedAt").isEmpty())
                .andExpect(jsonPath("$.items[1].reflectionStatus").value("NOT_STARTED"));

        // status 필터 및 페이지네이션
        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .param("status", "RESUBMITTED")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].submissionId").value(sub1Id));

        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .param("page", "0")
                        .param("size", "1")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].submissionId").value(sub2Id));

        // API-056: 본인 상세 조회 (이전 본문·보완 사유·검토자명 보존)
        mockMvc.perform(get("/api/v1/profile-submissions/" + sub1Id)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionId").value(sub1Id))
                .andExpect(jsonPath("$.employeeId").value(empId))
                .andExpect(jsonPath("$.status").value("RESUBMITTED"))
                .andExpect(jsonPath("$.revisionReason").value(revisionReason))
                .andExpect(jsonPath("$.approvedAt").isEmpty())
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty())
                .andExpect(jsonPath("$.reviewedByName").value("최팀장"))
                .andExpect(jsonPath("$.markdown").value(v1Md))
                .andExpect(jsonPath("$.fileStatus").isEmpty())
                .andExpect(jsonPath("$.graphSyncStatus").isEmpty())
                .andExpect(jsonPath("$.reflectionStatus").value("NOT_STARTED"));

        // 타인 상세 조회 -> 403 AUTH_FORBIDDEN
        mockMvc.perform(get("/api/v1/profile-submissions/" + sub1Id)
                        .header(HttpHeaders.AUTHORIZATION, otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 미존재 제출 ID -> 404 SUBMISSION_NOT_FOUND
        mockMvc.perform(get("/api/v1/profile-submissions/sub-does-not-exist")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SUBMISSION_NOT_FOUND"));
    }

    @Test
    void HR_전송_후_profile_file_및_graph_sync_상태에_따른_reflectionStatus_매핑을_검증한다() throws Exception {
        String empId = uniqueEmpId("SUB_REFLECT_");
        User employee = createUser(Role.EMPLOYEE, empId, "정반영");
        User teamLead = createUser(Role.TEAM_LEAD, uniqueEmpId("SUB_RLEAD_"), "한팀장");
        String token = bearer(employee);

        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", empId, "정반영");

        String subQueued = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 1, "QUEUED", "NOT_REQUESTED", false);
        String subReview = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 2, "REVIEW_REQUIRED", "NOT_REQUESTED", false);
        String subGraphPending = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 3, "COMPLETED", "PENDING", false);
        String subSynced = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 4, "COMPLETED", "SYNCED", true);
        String subSuperseded = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 5, "COMPLETED", "SUPERSEDED", false);
        String subFileFailed = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 6, "FAILED", "NOT_REQUESTED", false);
        String subGraphFailed = seedApprovedSubmission(empId, employee.id(), teamLead.id(), 7, "COMPLETED", "FAILED", false);

        assertReflectionDetail(token, subQueued, "PROCESSING", "QUEUED", "NOT_REQUESTED");
        assertReflectionDetail(token, subReview, "PROCESSING", "REVIEW_REQUIRED", "NOT_REQUESTED");
        assertReflectionDetail(token, subGraphPending, "PROCESSING", "COMPLETED", "PENDING");
        assertReflectionDetail(token, subSynced, "COMPLETED", "COMPLETED", "SYNCED");
        assertReflectionDetail(token, subSuperseded, "COMPLETED", "COMPLETED", "SUPERSEDED");
        assertReflectionDetail(token, subFileFailed, "FAILED", "FAILED", "NOT_REQUESTED");
        assertReflectionDetail(token, subGraphFailed, "FAILED", "COMPLETED", "FAILED");

        // 목록 조회에서도 7건 모두 APPROVED_TO_HR 및 approvedAt 포함 확인
        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .param("status", "APPROVED_TO_HR")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(7))
                .andExpect(jsonPath("$.items[0].approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].levelGrantReason").value("아키텍처 리딩 역량 우수"));
    }

    private void assertReflectionDetail(
            String token,
            String submissionId,
            String expectedReflection,
            String expectedFileStatus,
            String expectedGraphStatus
    ) throws Exception {
        mockMvc.perform(get("/api/v1/profile-submissions/" + submissionId)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED_TO_HR"))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.reviewedByName").value("한팀장"))
                .andExpect(jsonPath("$.fileStatus").value(expectedFileStatus))
                .andExpect(jsonPath("$.graphSyncStatus").value(expectedGraphStatus))
                .andExpect(jsonPath("$.reflectionStatus").value(expectedReflection));
    }

    private String seedApprovedSubmission(
            String employeeId,
            long employeeUserId,
            long reviewerUserId,
            int version,
            String fileStatus,
            String graphSyncStatus,
            boolean isActive
    ) throws Exception {
        String md = "# 반영 상태 테스트 " + employeeId + " v" + version + "\n";
        String fileId = seedProfileFile(employeeId, employeeUserId, version, fileStatus, isActive, md);
        String jobId = "job-ref-" + UUID.randomUUID().toString().replace("-", "");
        String jobStatus = "FAILED".equals(fileStatus) ? "FAILED"
                : ("QUEUED".equals(fileStatus) ? "QUEUED" : "SUCCEEDED");
        jdbcTemplate.update("""
                INSERT INTO processing_job (id, file_id, attempt, status, graph_sync_status, deadline_at)
                VALUES (?, ?, 1, ?, ?, NOW() + INTERVAL '15 minutes')
                """, jobId, fileId, jobStatus, graphSyncStatus);

        String subId = "sub-ref-" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO profile_submission (
                    id, employee_id, submitted_by_user_id, markdown_content, sha256,
                    status, level_grant_reason, reviewed_by_user_id, reviewed_at, profile_file_id
                )
                VALUES (?, ?, ?, ?, ?, 'APPROVED_TO_HR', '아키텍처 리딩 역량 우수', ?, NOW(), ?)
                """, subId, employeeId, employeeUserId, md, sha256(md), reviewerUserId, fileId);
        return subId;
    }

    @Test
    void HR이_CRLF로_올린_파일과_같은_내용을_LF로_제출하거나_다시_올리면_409로_막는다() throws Exception {
        String empId = uniqueEmpId("SUB_CRLF_");
        User employee = createUser(Role.EMPLOYEE, empId, "줄바꿈");
        User hr = createUser(Role.HR, null, "인사담당");
        String lfMarkdown = "# 윈도우 줄바꿈 경력 " + empId + "\n프로젝트 A\n";
        byte[] crlfBytes = lfMarkdown.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);

        // HR 직접 업로드(API-017 경로)로 CRLF 원본 등록
        String uploadedFileId = profileFileService
                .registerMarkdownFile(empId, "profile.md", crlfBytes, hr.id())
                .fileId();

        // 저장 원본은 CRLF 그대로 둔다
        String storagePath = jdbcTemplate.queryForObject(
                "SELECT storage_path FROM profile_file WHERE id = ?", String.class, uploadedFileId);
        assertThat(storage.load(storagePath)).isEqualTo(crlfBytes);

        // 팀원이 같은 내용을 LF로 제출 -> 409
        mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, bearer(employee))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonBody(lfMarkdown)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_IDENTICAL_TO_APPROVED"))
                .andExpect(jsonPath("$.existingFileId").value(uploadedFileId));

        // HR이 같은 내용을 LF로 다시 올려도 중복 -> 409
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> profileFileService.registerMarkdownFile(
                        empId, "profile.md", lfMarkdown.getBytes(StandardCharsets.UTF_8), hr.id()))
                .isInstanceOf(ProfileFileException.class)
                .hasFieldOrPropertyWithValue("code", "CLIENT_DUPLICATE_FILE");
    }

    private String seedProfileFile(
            String employeeId,
            long uploadedByUserId,
            int version,
            String status,
            boolean isActive,
            String markdown
    ) throws Exception {
        jdbcTemplate.update("INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT DO NOTHING", employeeId, employeeId);
        String fileId = "file-sub-" + UUID.randomUUID().toString().replace("-", "");
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
        String storagePath = storage.save(employeeId, fileId, bytes);
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', 'profile.md', ?, ?, ?, ?, ?, ?)
                """, fileId, employeeId, storagePath, sha256(markdown), version, status, isActive, uploadedByUserId);
        return fileId;
    }

    private User createUser(Role role, String employeeId, String name) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.insert(
                role.name().toLowerCase() + "-sub-" + suffix + "@sk.com",
                "bcrypt-hash",
                name,
                role,
                employeeId
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private String jsonBody(String markdown) {
        return objectMapper.writeValueAsString(Map.of("markdown", markdown));
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private static String sha256(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
