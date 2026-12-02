package com.jevra.server.user.admin;

import com.jevra.server.auth.RefreshTokenRepository;
import com.jevra.server.user.Role;
import com.jevra.server.user.admin.AdminUserRepository.DeleteTarget;
import com.jevra.server.user.admin.AdminUserRepository.Target;
import com.jevra.server.user.admin.dto.AdminUserItem;
import com.jevra.server.user.admin.dto.AdminUserListResponse;
import com.jevra.server.user.admin.dto.UpdateUserRequest;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * HR 사용자 관리 (API-061~063): 목록, 역할·팀·대표 직무·직책 수정, 소프트 삭제.
 *
 * <p>역할 변경은 그 사용자의 다음 토큰 재발급 때 Access 토큰에 반영된다 (재발급 시 DB의 역할로 토큰을 만든다).
 * 삭제는 Refresh 토큰을 모두 폐기하므로 재발급이 바로 막히고, 남은 Access 토큰은 유효 시간(30분) 안에 끝난다.
 * 단, HR 사용자 관리 API 자체는 요청자가 현재도 활성 HR인지 DB에서 확인해 강등·삭제된 HR을 즉시 차단한다.
 */
@Service
public class AdminUserService {

    private static final int MAX_SIZE = 100;

    private final AdminUserRepository repository;
    private final RefreshTokenRepository refreshTokenRepository;

    /** PostgreSQL 전용 트랜잭션. Neo4j 트랜잭션 매니저가 기본이 되는 문제는 AuthService 주석 참고. */
    private final TransactionTemplate tx;

    public AdminUserService(AdminUserRepository repository,
                            RefreshTokenRepository refreshTokenRepository,
                            DataSource dataSource) {
        this.repository = repository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public AdminUserListResponse list(long hrUserId, String q, Role role, String teamId, int page, int size) {
        requireActiveHr(hrUserId);
        if (page < 0) {
            throw UserAdminException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw UserAdminException.badRequest("CLIENT_VALIDATION_ERROR", "size는 1 이상 " + MAX_SIZE + " 이하여야 합니다.");
        }
        return new AdminUserListResponse(
                repository.findActive(q, role, teamId, page, size), page, size, repository.countActive(q, role, teamId));
    }

    public AdminUserItem update(long hrUserId, long userId, UpdateUserRequest request) {
        return tx.execute(status -> {
            requireActiveHr(hrUserId);
            Target target = repository.lockActive(userId).orElseThrow(() -> UserAdminException.userNotFound(userId));
            if (request.role() != null && request.role() != target.role() && userId == hrUserId) {
                throw UserAdminException.badRequest("CANNOT_CHANGE_OWN_ROLE", "자기 자신의 역할은 바꿀 수 없습니다.");
            }
            String employeeId = target.employeeId();
            if (request.touchesEmployee() && employeeId == null) {
                throw UserAdminException.badRequest("USER_EMPLOYEE_NOT_LINKED",
                        "구성원 ID가 연결되지 않은 계정에는 팀·직무·직책을 지정할 수 없습니다.");
            }
            if (employeeId != null && request.touchesEmployee()) {
                repository.ensureEmployee(employeeId, target.name());
            }

            String teamId = blankToNull(request.teamId());
            if (request.teamId() != null) {
                if (teamId != null && !repository.teamExists(teamId)) {
                    throw UserAdminException.badRequest("TEAM_NOT_FOUND", "존재하지 않는 팀입니다: " + teamId);
                }
                if (!Objects.equals(teamId, repository.currentTeamId(employeeId).orElse(null))) {
                    repository.moveTeam(employeeId, teamId);
                }
            }
            if (request.jobId() != null) {
                String jobId = blankToNull(request.jobId());
                if (jobId != null && !repository.jobExists(jobId)) {
                    throw UserAdminException.badRequest("JOB_NOT_FOUND", "존재하지 않는 직무입니다: " + jobId);
                }
                repository.updateJob(employeeId, jobId);
            }
            if (request.position() != null) {
                repository.updatePosition(employeeId, blankToNull(request.position()));
            }
            if (request.role() != null && request.role() != target.role()) {
                repository.updateRole(userId, request.role());
            }

            updateLeadership(target, request, teamId);
            return repository.findActiveItem(userId).orElseThrow(() -> UserAdminException.userNotFound(userId));
        });
    }

    /**
     * 팀장 지정: 최종 역할이 팀장이고 팀을 함께 보냈으면 그 팀의 팀장으로 지정한다 (기존 팀장은 해제).
     * 팀장이 아니게 되거나 팀 배정을 해제하면 맡던 팀의 팀장 지정을 해제한다.
     */
    private void updateLeadership(Target target, UpdateUserRequest request, String teamId) {
        String employeeId = target.employeeId();
        if (employeeId == null) {
            return;
        }
        Role finalRole = request.role() != null ? request.role() : target.role();
        if (finalRole != Role.TEAM_LEAD) {
            if (target.role() == Role.TEAM_LEAD) {
                repository.clearLeader(employeeId);
            }
            return;
        }
        if (request.teamId() != null) {
            if (teamId == null) {
                repository.clearLeader(employeeId);
            } else {
                repository.assignLeader(employeeId, teamId);
            }
        }
    }

    public void delete(long hrUserId, long userId) {
        tx.executeWithoutResult(status -> {
            requireActiveHr(hrUserId);
            if (userId == hrUserId) {
                throw UserAdminException.badRequest("CANNOT_DELETE_SELF", "자기 자신은 삭제할 수 없습니다.");
            }
            DeleteTarget target = repository.lockForDelete(userId)
                    .orElseThrow(() -> UserAdminException.userNotFound(userId));
            if (target.active()) {
                repository.softDelete(userId);
            }
            if (target.employeeId() != null) {
                repository.clearLeader(target.employeeId());
            }
            refreshTokenRepository.revokeAllForUser(userId);
        });
    }

    private void requireActiveHr(long hrUserId) {
        if (!repository.isActiveHr(hrUserId)) {
            throw UserAdminException.forbidden("HR_REQUIRED", "활성 HR 권한이 필요합니다.");
        }
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
