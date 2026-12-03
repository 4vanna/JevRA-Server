package com.jevra.server.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.auth.AccessTokenIssuer;
import com.jevra.server.profile.storage.ProfileFileNotFoundException;
import com.jevra.server.profile.storage.ProfileFileStorage;
import com.jevra.server.user.Role;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * #81 (JEV-157) 팀장 경력 제출 검토·보완 요청 및 HR 전송 통합 테스트:
 * <ul>
 *   <li>API-057 {@code GET /api/v1/team-lead/profile-submissions} (담당 팀원 범위, 타 팀/과거 팀원/본인 제외, HR 대행, 필터, isNewProfile)</li>
 *   <li>API-058 {@code GET /api/v1/team-lead/profile-submissions/{submissionId}} (기존 승인본 비교 / 신규 구성원 null / 범위 밖 403 / 404)</li>
 *   <li>API-059 {@code POST /api/v1/team-lead/profile-submissions/{submissionId}/request-revision} (reason 필수, 상태 409, 내 제출 목록 연동)</li>
 *   <li>API-060 {@code POST /api/v1/team-lead/profile-submissions/{submissionId}/approve} (S3 저장, profile_file/processing_job 생성, API-019/020 submissionId·approvedAt, 비동기 정규화 시작, 롤백 시 S3 보상 삭제)</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class TeamLeadSubmissionApiTests {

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
    ProfileSubmissionRepository submissionRepository;

    @Autowired
    ProfileFileRepository profileFileRepository;

    @Autowired
    ProfileAccessScope accessScope;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    ProfileNormalizationService normalizationService;

    @Test
    void 팀장_범위_타팀_403_신규기존_비교본_및_HR_대행처리를_검증한다() throws Exception {
        String leadAEmpId = uniqueEmpId("TL_A_");
        String existingEmpId = uniqueEmpId("MEM_EX_");
        String newEmpId = uniqueEmpId("MEM_NEW_");
        String formerEmpId = uniqueEmpId("MEM_OLD_");
        String leadBEmpId = uniqueEmpId("TL_B_");
        String otherEmpId = uniqueEmpId("MEM_B_");
        String leaderlessEmpId = uniqueEmpId("MEM_NOLEAD_");

        User leadA = createUser(Role.TEAM_LEAD, leadAEmpId, "김팀장A");
        User existingMember = createUser(Role.EMPLOYEE, existingEmpId, "기존팀원");
        User newMember = createUser(Role.EMPLOYEE, newEmpId, "신규팀원");
        User formerMember = createUser(Role.EMPLOYEE, formerEmpId, "과거팀원");
        User leadB = createUser(Role.TEAM_LEAD, leadBEmpId, "이팀장B");
        User otherMember = createUser(Role.EMPLOYEE, otherEmpId, "타팀원");
        User leaderlessMember = createUser(Role.EMPLOYEE, leaderlessEmpId, "무팀장팀원");
        User hr = createUser(Role.HR, null, "박인사");
        User pm = createUser(Role.PM, null, "최피엠");

        for (User u : List.of(leadA, existingMember, newMember, formerMember, leadB, otherMember, leaderlessMember)) {
            seedEmployee(u.employeeId(), u.name());
        }

        String teamA = seedTeam("컨설팅A팀-" + uniqueTag(), leadAEmpId);
        String teamB = seedTeam("플랫폼B팀-" + uniqueTag(), leadBEmpId);
        String teamC = seedTeam("팀장없는C팀-" + uniqueTag(), null);

        // 팀 A: 팀장 본인 + 활성 팀원 2명 + 과거 소속 팀원 1명
        seedMembership(leadAEmpId, teamA, true, true);
        seedMembership(existingEmpId, teamA, true, true);
        seedMembership(newEmpId, teamA, true, true);
        seedMembership(formerEmpId, teamA, false, true);
        // 팀 B, 팀 C
        seedMembership(leadBEmpId, teamB, true, true);
        seedMembership(otherEmpId, teamB, true, true);
        seedMembership(leaderlessEmpId, teamC, true, true);

        // existingMember에게만 기존 활성 승인본 파일 부여
        String approvedMd = "# 기존 승인 경력\n- 2024 클라우드 전환\n";
        String approvedFileId = seedActiveProfileFile(existingEmpId, existingMember.id(), approvedMd);

        // 각 구성원이 경력 제출 (API-054)
        String existingSubId = submitMarkdown(bearer(existingMember), "# 수정 경력 " + existingEmpId + "\n- 2025 AI 플랫폼\n");
        String newSubId = submitMarkdown(bearer(newMember), "# 신규 경력 " + newEmpId + "\n- 2025 입사\n");
        String formerSubId = submitMarkdown(bearer(formerMember), "# 과거 팀원 경력 " + formerEmpId + "\n");
        String otherSubId = submitMarkdown(bearer(otherMember), "# 타 팀원 경력 " + otherEmpId + "\n");
        String leadSelfSubId = submitMarkdown(bearer(leadA), "# 팀장 본인 경력 " + leadAEmpId + "\n");
        String leaderlessSubId = submitMarkdown(bearer(leaderlessMember), "# 무팀장 팀원 경력 " + leaderlessEmpId + "\n");

        // 1) EMPLOYEE · PM은 403
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, bearer(existingMember)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, bearer(pm)))
                .andExpect(status().isForbidden());

        // 2) 팀장 A 목록 조회: 담당 활성 팀원(existingMember, newMember)만 노출 (본인·과거팀원·타팀원·무팀장팀원 제외)
        MvcResult leadAList = mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn();
        List<String> visibleIds = JsonPath.read(leadAList.getResponse().getContentAsString(), "$.items[*].submissionId");
        assertThat(visibleIds).containsExactlyInAnyOrder(existingSubId, newSubId);

        // isNewProfile 및 employeeId/status 필터 확인
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .param("employeeId", existingEmpId)
                        .param("status", "SUBMITTED")
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].submissionId").value(existingSubId))
                .andExpect(jsonPath("$.items[0].employeeName").value("기존팀원"))
                .andExpect(jsonPath("$.items[0].isNewProfile").value(false));

        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .param("employeeId", newEmpId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].submissionId").value(newSubId))
                .andExpect(jsonPath("$.items[0].isNewProfile").value(true));

        // 팀장이 범위 밖 employeeId로 필터 시 403
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .param("employeeId", otherEmpId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions")
                        .param("employeeId", leadAEmpId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

        // 3) 상세 조회: 기존 팀원(approvedMarkdown 존재) vs 신규 팀원(approvedMarkdown=null)
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions/" + existingSubId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionId").value(existingSubId))
                .andExpect(jsonPath("$.employeeId").value(existingEmpId))
                .andExpect(jsonPath("$.employeeName").value("기존팀원"))
                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.submittedMarkdown").value("# 수정 경력 " + existingEmpId + "\n- 2025 AI 플랫폼\n"))
                .andExpect(jsonPath("$.approvedMarkdown").value(approvedMd))
                .andExpect(jsonPath("$.approvedFileId").value(approvedFileId));

        mockMvc.perform(get("/api/v1/team-lead/profile-submissions/" + newSubId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionId").value(newSubId))
                .andExpect(jsonPath("$.approvedMarkdown").isEmpty())
                .andExpect(jsonPath("$.approvedFileId").isEmpty());

        // 4) 범위 밖 상세·보완요청·HR전송 모두 403 (타팀원, 과거팀원, 팀장 본인)
        for (String outOfScopeSubId : List.of(otherSubId, formerSubId, leadSelfSubId, leaderlessSubId)) {
            mockMvc.perform(get("/api/v1/team-lead/profile-submissions/" + outOfScopeSubId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

            mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + outOfScopeSubId + "/request-revision")
                            .header(HttpHeaders.AUTHORIZATION, bearer(leadA))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("reason", "권한 없음 테스트"))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

            mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + outOfScopeSubId + "/approve")
                            .header(HttpHeaders.AUTHORIZATION, bearer(leadA))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", "권한 없음"))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
        }

        // 없는 submissionId -> 404
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions/sub-missing-" + uniqueTag())
                        .header(HttpHeaders.AUTHORIZATION, bearer(leadA)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SUBMISSION_NOT_FOUND"));

        // 5) HR은 같은 API로 팀장 본인 제출 및 팀장이 없는 팀 제출을 조회·승인할 수 있다
        mockMvc.perform(get("/api/v1/team-lead/profile-submissions/" + leadSelfSubId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(leadAEmpId));

        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + leadSelfSubId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", "HR 대행 승인"))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("APPROVED_TO_HR"));

        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + leaderlessSubId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", "팀장 공석 대행 승인"))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("APPROVED_TO_HR"));
    }

    @Test
    void 보완_요청_사유검증_상태충돌_및_재제출_후_HR_전송_파이프라인_연계를_검증한다() throws Exception {
        String leadEmpId = uniqueEmpId("TL_FLOW_");
        String memberEmpId = uniqueEmpId("MEM_FLOW_");
        User lead = createUser(Role.TEAM_LEAD, leadEmpId, "정팀장");
        User member = createUser(Role.EMPLOYEE, memberEmpId, "강구성");
        User hr = createUser(Role.HR, null, "한인사");

        seedEmployee(leadEmpId, lead.name());
        seedEmployee(memberEmpId, member.name());
        String teamId = seedTeam("플로우팀-" + uniqueTag(), leadEmpId);
        seedMembership(leadEmpId, teamId, true, true);
        seedMembership(memberEmpId, teamId, true, true);

        // 기존 v1 활성 파일 세팅 (HR 전송 후 v2 생성 및 기존 활성 유지 확인용)
        String v1Md = "# v1 기존 경력 " + memberEmpId + "\n";
        String v1FileId = seedActiveProfileFile(memberEmpId, member.id(), v1Md);

        // 1) 팀원 1차 제출
        String firstSubId = submitMarkdown(bearer(member), "# 1차 제출 " + memberEmpId + "\n- 기간 누락\n");

        // reason 누락/공백 -> 400
        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + firstSubId + "/request-revision")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CLIENT_VALIDATION_ERROR"));

        // 2) 팀장 보완 요청 -> 200, REVISION_REQUESTED
        String revisionReason = "2025년 프로젝트 역할과 기술 스택을 보완해 주세요.";
        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + firstSubId + "/request-revision")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", revisionReason))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionId").value(firstSubId))
                .andExpect(jsonPath("$.status").value("REVISION_REQUESTED"))
                .andExpect(jsonPath("$.revisionReason").value(revisionReason))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty());

        // 팀원의 내 제출 목록(API-055)에 보완 요청 상태와 사유가 보인다
        mockMvc.perform(get("/api/v1/profile-submissions/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].submissionId").value(firstSubId))
                .andExpect(jsonPath("$.items[0].status").value("REVISION_REQUESTED"))
                .andExpect(jsonPath("$.items[0].revisionReason").value(revisionReason));

        // 이미 REVISION_REQUESTED 상태에서는 보완 요청·HR 전송 모두 409 SUBMISSION_INVALID_STATE
        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + firstSubId + "/request-revision")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "중복 요청"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_INVALID_STATE"));

        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + firstSubId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", "잘못된 상태"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_INVALID_STATE"));

        // 3) 팀원 보완 후 재제출 -> 1차 건은 RESUBMITTED, 2차 건은 SUBMITTED
        String secondMd = "# 2차 보완 제출 " + memberEmpId + "\n- 2025.01~2025.11 백엔드 아키텍트 (Java, Spring Boot)\n";
        String secondSubId = submitMarkdown(bearer(member), secondMd);

        // 4) 팀장 HR 전송 승인 -> 202 Accepted
        String levelReason = "아키텍처 설계 리딩 및 고객사 대응 역량을 고려해 Lv.3 유지 적합";
        MvcResult approveResult = mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + secondSubId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", levelReason))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.submissionId").value(secondSubId))
                .andExpect(jsonPath("$.status").value("APPROVED_TO_HR"))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.levelGrantReason").value(levelReason))
                .andExpect(jsonPath("$.fileId").isNotEmpty())
                .andExpect(jsonPath("$.latestJobId").isNotEmpty())
                .andExpect(jsonPath("$.fileStatus").value("QUEUED"))
                .andReturn();

        String approveJson = approveResult.getResponse().getContentAsString();
        String createdFileId = JsonPath.read(approveJson, "$.fileId");
        String createdJobId = JsonPath.read(approveJson, "$.latestJobId");

        // DB 정합성: profile_file(submission_id, approved_at, uploaded_by=제출자, version=2) & S3 원문 일치
        Map<String, Object> fileRow = jdbcTemplate.queryForMap("""
                SELECT submission_id, approved_at, uploaded_by, version, storage_path, sha256
                FROM profile_file
                WHERE id = ?
                """, createdFileId);
        assertThat(fileRow.get("submission_id")).isEqualTo(secondSubId);
        assertThat(fileRow.get("approved_at")).isNotNull();
        assertThat(((Number) fileRow.get("uploaded_by")).longValue()).isEqualTo(member.id());
        assertThat(((Number) fileRow.get("version")).intValue()).isEqualTo(2);
        assertThat(fileRow.get("sha256")).isEqualTo(sha256(secondMd));

        byte[] storedBytes = storage.load((String) fileRow.get("storage_path"));
        assertThat(new String(storedBytes, StandardCharsets.UTF_8)).isEqualTo(secondMd);

        Map<String, Object> subRow = jdbcTemplate.queryForMap("""
                SELECT status, level_grant_reason, profile_file_id, reviewed_by_user_id, reviewed_at
                FROM profile_submission
                WHERE id = ?
                """, secondSubId);
        assertThat(subRow.get("status")).isEqualTo("APPROVED_TO_HR");
        assertThat(subRow.get("level_grant_reason")).isEqualTo(levelReason);
        assertThat(subRow.get("profile_file_id")).isEqualTo(createdFileId);
        assertThat(((Number) subRow.get("reviewed_by_user_id")).longValue()).isEqualTo(lead.id());
        assertThat(subRow.get("reviewed_at")).isNotNull();

        // API-019 목록 & API-020 상세 응답에 submissionId와 approvedAt이 노출된다
        mockMvc.perform(get("/api/v1/profile-files/" + createdFileId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileId").value(createdFileId))
                .andExpect(jsonPath("$.submissionId").value(secondSubId))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty());

        MvcResult fileList = mockMvc.perform(get("/api/v1/profile-files")
                        .param("employeeId", memberEmpId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(hr)))
                .andExpect(status().isOk())
                .andReturn();
        List<Map<String, Object>> fileItems = JsonPath.read(fileList.getResponse().getContentAsString(), "$.items");
        Map<String, Object> approvedItem = fileItems.stream()
                .filter(it -> createdFileId.equals(it.get("fileId")))
                .findFirst()
                .orElseThrow();
        assertThat(approvedItem.get("submissionId")).isEqualTo(secondSubId);
        assertThat(approvedItem.get("approvedAt")).isNotNull();

        // 비동기 정규화 파이프라인이 실제로 실행되어 processing_job이 SUCCEEDED(mock AI)에 도달한다
        long deadline = System.currentTimeMillis() + 5_000L;
        String jobStatus = "QUEUED";
        while (System.currentTimeMillis() < deadline) {
            jobStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM processing_job WHERE id = ?", String.class, createdJobId);
            if (!"QUEUED".equals(jobStatus) && !"RUNNING".equals(jobStatus)) {
                break;
            }
            Thread.sleep(30L);
        }
        assertThat(jobStatus).isEqualTo("SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM profile_file WHERE id = ?", String.class, createdFileId))
                .isEqualTo("REVIEW_REQUIRED");
        // 새 파일 검토 중에도 기존 v1 활성 파일은 비지 않고 유지된다
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_active FROM profile_file WHERE id = ?", Boolean.class, v1FileId))
                .isTrue();

        // 이미 APPROVED_TO_HR 상태에서는 중복 승인·보완 요청 모두 409 SUBMISSION_INVALID_STATE
        mockMvc.perform(post("/api/v1/team-lead/profile-submissions/" + secondSubId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("levelGrantReason", "중복 승인"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBMISSION_INVALID_STATE"));
    }

    @Test
    void HR_전송_트랜잭션_롤백시_저장한_S3_객체가_보상_삭제된다() throws Exception {
        String leadEmpId = uniqueEmpId("TL_RB_");
        String memberEmpId = uniqueEmpId("MEM_RB_");
        User lead = createUser(Role.TEAM_LEAD, leadEmpId, "롤백팀장");
        User member = createUser(Role.EMPLOYEE, memberEmpId, "롤백팀원");

        seedEmployee(leadEmpId, lead.name());
        seedEmployee(memberEmpId, member.name());
        String teamId = seedTeam("롤백팀-" + uniqueTag(), leadEmpId);
        seedMembership(leadEmpId, teamId, true, true);
        seedMembership(memberEmpId, teamId, true, true);

        String subId = submitMarkdown(bearer(member), "# 롤백 검증 경력 " + memberEmpId + "\n");

        List<String> savedPaths = new ArrayList<>();
        List<String> deletedPaths = new ArrayList<>();
        ProfileFileStorage trackingStorage = new ProfileFileStorage() {
            @Override
            public String save(String employeeId, String fileId, byte[] content) {
                String path = storage.save(employeeId, fileId, content);
                savedPaths.add(path);
                return path;
            }

            @Override
            public byte[] load(String storagePath) {
                return storage.load(storagePath);
            }

            @Override
            public void delete(String storagePath) {
                deletedPaths.add(storagePath);
                storage.delete(storagePath);
            }
        };

        // 트랜잭션 콜백이 실패하도록 주입하여 DB 롤백 + S3 보상 삭제 경로를 결정적으로 검증한다
        TransactionTemplate failingTxTemplate = new TransactionTemplate(transactionTemplate.getTransactionManager()) {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> action) {
                return super.execute(status -> {
                    action.doInTransaction(status);
                    throw new IllegalStateException("simulated db commit failure");
                });
            }
        };

        TeamLeadSubmissionService isolatedService = new TeamLeadSubmissionService(
                submissionRepository,
                profileFileRepository,
                trackingStorage,
                accessScope,
                failingTxTemplate,
                normalizationService
        );

        Jwt leadJwt = Jwt.withTokenValue("test-token")
                .header("alg", "HS256")
                .subject(String.valueOf(lead.id()))
                .claim("role", Role.TEAM_LEAD.name())
                .claim("employeeId", leadEmpId)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(600))
                .build();

        assertThatThrownBy(() -> isolatedService.approveAndForwardToHr(leadJwt, subId, "롤백 테스트"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated db commit failure");

        // 1) S3에 저장된 객체가 즉시 보상 삭제되었고, 실제로 스토리지에 남아 있지 않아야 한다
        assertThat(savedPaths).hasSize(1);
        assertThat(deletedPaths).containsExactlyElementsOf(savedPaths);
        assertThatThrownBy(() -> storage.load(savedPaths.get(0)))
                .isInstanceOf(ProfileFileNotFoundException.class);

        // 2) DB 트랜잭션도 완전히 롤백되어 제출 상태가 SUBMITTED 그대로이고 profile_file이 없다
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM profile_submission WHERE id = ?", String.class, subId))
                .isEqualTo("SUBMITTED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM profile_file WHERE submission_id = ?", Integer.class, subId))
                .isZero();
    }

    private User createUser(Role role, String employeeId, String name) {
        return userRepository.insert(
                "tl-" + UUID.randomUUID() + "@sk.com",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                name,
                role,
                employeeId
        );
    }

    private String bearer(User user) {
        return "Bearer " + accessTokenIssuer.issue(user);
    }

    private void seedEmployee(String employeeId, String displayName) {
        jdbcTemplate.update(
                "INSERT INTO employee (id, display_name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                employeeId, displayName
        );
    }

    private String seedTeam(String name, String leaderEmployeeId) {
        String teamId = "T8" + String.format("%05d", Math.abs(UUID.randomUUID().hashCode()) % 100000);
        jdbcTemplate.update(
                "INSERT INTO team (id, name, leader_employee_id) VALUES (?, ?, ?)",
                teamId, name, leaderEmployeeId
        );
        return teamId;
    }

    private void seedMembership(String employeeId, String teamId, boolean isCurrent, boolean isActive) {
        jdbcTemplate.update("""
                INSERT INTO organization_membership (id, employee_id, team_id, start_date, is_current, is_active)
                VALUES (?, ?, ?, DATE '2025-01-01', ?, ?)
                """, "om-" + UUID.randomUUID(), employeeId, teamId, isCurrent, isActive);
    }

    private String seedActiveProfileFile(String employeeId, long uploadedByUserId, String markdown) {
        String fileId = "file-" + UUID.randomUUID().toString().replace("-", "");
        String storagePath = storage.save(employeeId, fileId, markdown.getBytes(StandardCharsets.UTF_8));
        jdbcTemplate.update("""
                INSERT INTO profile_file (
                    id, employee_id, input_kind, file_name, storage_path,
                    sha256, version, status, is_active, uploaded_by
                )
                VALUES (?, ?, 'MARKDOWN', ?, ?, ?, 1, 'COMPLETED', TRUE, ?)
                """, fileId, employeeId, employeeId + ".md", storagePath, sha256(markdown), uploadedByUserId);
        return fileId;
    }

    private String submitMarkdown(String token, String markdown) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/profile-submissions")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("markdown", markdown))))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.submissionId");
    }

    private static String uniqueEmpId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6);
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
