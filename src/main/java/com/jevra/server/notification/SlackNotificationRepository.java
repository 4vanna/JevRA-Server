package com.jevra.server.notification;

import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Slack 알림 발송 이력({@code slack_notification_log}) 관리 및 알림 대상 조회 리포지토리 (#167, JEV-240).
 */
@Repository
public class SlackNotificationRepository {

    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcClient jdbcClient;

    public SlackNotificationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * {@code dedup_key}를 원자적으로 점유한다. 이미 기록이 있으면 {@code false}를 반환한다.
     */
    public boolean claim(
            String dedupKey,
            String eventType,
            String targetType,
            String targetRef,
            Long recipientUserId,
            String employeeId
    ) {
        int inserted = jdbcClient.sql("""
                        INSERT INTO slack_notification_log
                            (dedup_key, event_type, target_type, target_ref, recipient_user_id, employee_id, status)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                        ON CONFLICT (dedup_key) DO NOTHING
                        """)
                .params(dedupKey, eventType, targetType, targetRef, recipientUserId, employeeId)
                .update();
        return inserted > 0;
    }

    public void markSent(String dedupKey, String targetRef, String slackTs) {
        jdbcClient.sql("""
                        UPDATE slack_notification_log
                        SET status = 'SENT',
                            target_ref = COALESCE(?, target_ref),
                            slack_ts = ?,
                            error_message = NULL,
                            sent_at = NOW()
                        WHERE dedup_key = ?
                        """)
                .params(targetRef, slackTs, dedupKey)
                .update();
    }

    public void markSkipped(String dedupKey, String reason) {
        jdbcClient.sql("""
                        UPDATE slack_notification_log
                        SET status = 'SKIPPED',
                            error_message = ?
                        WHERE dedup_key = ?
                        """)
                .params(truncate(reason), dedupKey)
                .update();
    }

    public void markFailed(String dedupKey, String errorMessage) {
        jdbcClient.sql("""
                        UPDATE slack_notification_log
                        SET status = 'FAILED',
                            error_message = ?
                        WHERE dedup_key = ?
                        """)
                .params(truncate(errorMessage), dedupKey)
                .update();
    }

    /** 파일의 최신 {@code REVIEW_REQUIRED} 판정 건수·묶음 수와 구성원 이름을 조회한다. */
    public HrReviewSummary findHrReviewSummary(String fileId, String employeeId) {
        return jdbcClient.sql("""
                        SELECT
                            COALESCE((SELECT display_name FROM employee WHERE id = ?), ?) AS employee_name,
                            COUNT(dl.id) AS review_count,
                            COUNT(DISTINCT dl.review_cluster_id) AS cluster_count
                        FROM source_row sr
                        JOIN decision_log dl ON dl.source_row_id = sr.id
                        WHERE sr.file_id = ?
                          AND dl.is_latest = TRUE
                          AND dl.status = 'REVIEW_REQUIRED'
                        """)
                .params(employeeId, employeeId, fileId)
                .query((rs, rowNum) -> new HrReviewSummary(
                        rs.getString("employee_name"),
                        rs.getInt("review_count"),
                        rs.getInt("cluster_count")
                ))
                .single();
    }

    /**
     * 프로젝트 종료 알림 대상 수행이력을 조회한다.
     *
     * <ul>
     *   <li>{@code is_active = TRUE} AND {@code relation_type IN ('DIRECT', 'COLLABORATION')}만 포함</li>
     *   <li>{@code end_date}가 있으면 {@code end_date = today} (D-day)</li>
     *   <li>{@code end_date IS NULL}이고 {@code end_month}만 있으면 다음 달 1일에 전월({@code YYYY-MM}) 대상 포함</li>
     * </ul>
     */
    public List<EndingParticipation> findEndingParticipations(LocalDate today) {
        boolean isFirstDayOfMonth = today.getDayOfMonth() == 1;
        String previousMonth = YearMonth.from(today).minusMonths(1).toString();
        return jdbcClient.sql("""
                        SELECT
                            p.id AS participation_id,
                            p.employee_id,
                            e.display_name AS employee_name,
                            p.project_id,
                            pr.name AS project_name,
                            p.end_date,
                            TRIM(p.end_month) AS end_month
                        FROM participation p
                        JOIN employee e ON e.id = p.employee_id
                        JOIN project pr ON pr.id = p.project_id
                        WHERE p.is_active = TRUE
                          AND p.relation_type IN ('DIRECT', 'COLLABORATION')
                          AND (
                              p.end_date = ?
                              OR (p.end_date IS NULL AND ? = TRUE AND p.end_month = ?)
                          )
                        ORDER BY p.id
                        """)
                .params(Date.valueOf(today), isFirstDayOfMonth, previousMonth)
                .query((rs, rowNum) -> {
                    Date endDate = rs.getDate("end_date");
                    return new EndingParticipation(
                            rs.getString("participation_id"),
                            rs.getString("employee_id"),
                            rs.getString("employee_name"),
                            rs.getString("project_id"),
                            rs.getString("project_name"),
                            endDate == null ? null : endDate.toLocalDate(),
                            rs.getString("end_month")
                    );
                })
                .list();
    }

    /**
     * 팀 결정사항 #11에 따라 {@code employee.current_team_id} 캐시가 아닌
     * {@code organization_membership(is_current = TRUE AND is_active = TRUE)} 기준으로 현재 팀장을 조회한다.
     * 본인({@code employeeId})이 팀장인 경우는 제외한다.
     */
    public List<TeamLeaderRecipient> findTeamLeaders(String employeeId) {
        return jdbcClient.sql("""
                        SELECT DISTINCT ON (u.id)
                            u.id AS user_id,
                            u.email,
                            u.name,
                            u.slack_team_id,
                            u.slack_user_id,
                            t.name AS team_name
                        FROM organization_membership om
                        JOIN team t ON t.id = om.team_id
                        JOIN users u ON u.employee_id = t.leader_employee_id
                        WHERE om.employee_id = ?
                          AND om.is_current = TRUE
                          AND om.is_active = TRUE
                          AND t.leader_employee_id IS NOT NULL
                          AND t.leader_employee_id <> ?
                          AND u.is_active = TRUE
                        ORDER BY u.id, om.is_primary DESC, t.id
                        """)
                .params(employeeId, employeeId)
                .query((rs, rowNum) -> new TeamLeaderRecipient(
                        rs.getLong("user_id"),
                        rs.getString("email"),
                        rs.getString("name"),
                        rs.getString("slack_team_id"),
                        rs.getString("slack_user_id"),
                        rs.getString("team_name")
                ))
                .list();
    }

    public Optional<UserRecipient> findActiveUserByEmployeeId(String employeeId) {
        return jdbcClient.sql("""
                        SELECT id, email, name, slack_team_id, slack_user_id
                        FROM users
                        WHERE employee_id = ?
                          AND is_active = TRUE
                        LIMIT 1
                        """)
                .param(employeeId)
                .query((rs, rowNum) -> new UserRecipient(
                        rs.getLong("id"),
                        rs.getString("email"),
                        rs.getString("name"),
                        rs.getString("slack_team_id"),
                        rs.getString("slack_user_id")
                ))
                .optional();
    }

    /** 팀장 검토 대기({@code SUBMITTED}) 중인 경력 제출 건이 이미 있는지 확인한다. */
    public boolean hasPendingSubmission(String employeeId) {
        Boolean exists = jdbcClient.sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM profile_submission
                            WHERE employee_id = ?
                              AND status = 'SUBMITTED'
                        )
                        """)
                .param(employeeId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_ERROR_LENGTH ? value : value.substring(0, MAX_ERROR_LENGTH);
    }

    public record HrReviewSummary(String employeeName, int reviewCount, int clusterCount) {
    }

    public record EndingParticipation(
            String participationId,
            String employeeId,
            String employeeName,
            String projectId,
            String projectName,
            LocalDate endDate,
            String endMonth
    ) {
        public String periodKey() {
            return endDate != null ? endDate.toString() : endMonth;
        }

        public String periodLabel() {
            return endDate != null
                    ? endDate.toString()
                    : endMonth + "월 종료 예정(정확한 일자 확인 필요)";
        }
    }

    public record TeamLeaderRecipient(
            long userId,
            String email,
            String name,
            String slackTeamId,
            String slackUserId,
            String teamName
    ) {
    }

    public record UserRecipient(
            long userId,
            String email,
            String name,
            String slackTeamId,
            String slackUserId
    ) {
    }
}
