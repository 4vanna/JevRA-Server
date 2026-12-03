package com.jevra.server.profile;

import com.jevra.server.profile.dto.DecisionItem;
import com.jevra.server.profile.dto.DecisionListResponse;
import com.jevra.server.profile.dto.HrDecisionListResponse;
import com.jevra.server.profile.dto.SourceRowItem;
import com.jevra.server.profile.dto.SourceRowListResponse;
import com.jevra.server.standard.StandardEntityType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 경력 파일 원문 행·정규화 판정 조회 서비스 (API-023, API-024, API-065).
 *
 * <p>파일별 조회는 {@link ProfileAccessScope}로 역할·소속별 구성원 접근 범위를 강제하고,
 * 전체 판정 이력 조회(API-065)는 HR 전용 컨트롤러에서 호출한다.
 */
@Service
public class ProfileNormalizationQueryService {

    private static final int DEFAULT_DECISION_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;

    private final ProfileFileRepository profileFileRepository;
    private final ProfileNormalizationResultRepository resultRepository;
    private final ProfileAccessScope accessScope;

    public ProfileNormalizationQueryService(
            ProfileFileRepository profileFileRepository,
            ProfileNormalizationResultRepository resultRepository,
            ProfileAccessScope accessScope
    ) {
        this.profileFileRepository = profileFileRepository;
        this.resultRepository = resultRepository;
        this.accessScope = accessScope;
    }

    /** API-023: 파일별 원문 추출 행 목록 조회. */
    @Transactional(readOnly = true)
    public SourceRowListResponse listSourceRows(
            Jwt principal,
            String fileId,
            String section,
            int page,
            int size
    ) {
        validatePagination(page, size);
        ProfileFileRepository.FileOwnerRef owner = requireAccessibleFile(principal, fileId);

        List<SourceRowItem> items = resultRepository.findSourceRowsByFile(fileId, section, page, size);
        long total = resultRepository.countSourceRowsByFile(fileId, section);
        return new SourceRowListResponse(owner.fileId(), owner.employeeId(), items, page, size, total);
    }

    /**
     * API-024: 파일별 정규화 판정 목록 조회.
     *
     * <p>Notion 명세에 따라 {@code page}와 {@code size}를 모두 생략하면 해당 파일의 판정 전체를 반환한다.
     * 둘 중 하나라도 지정하면 페이지네이션을 적용한다.
     */
    @Transactional(readOnly = true)
    public DecisionListResponse listDecisions(
            Jwt principal,
            String fileId,
            DecisionStatus status,
            String rawEntityType,
            DecisionMethod method,
            String query,
            boolean latestOnly,
            Integer page,
            Integer size
    ) {
        Integer resolvedPage = null;
        Integer resolvedSize = null;
        if (page != null || size != null) {
            int p = page == null ? 0 : page;
            int s = size == null ? DEFAULT_DECISION_PAGE_SIZE : size;
            validatePagination(p, s);
            resolvedPage = p;
            resolvedSize = s;
        }

        StandardEntityType entityType = parseOptionalEntityType(rawEntityType);
        ProfileFileRepository.FileOwnerRef owner = requireAccessibleFile(principal, fileId);

        DecisionSearchFilter filter = DecisionSearchFilter.forFile(
                fileId,
                status,
                entityType,
                method,
                query,
                latestOnly
        );
        List<DecisionItem> items = resultRepository.findDecisions(filter, resolvedPage, resolvedSize);
        long total = resolvedPage == null
                ? items.size()
                : resultRepository.countDecisions(filter);
        int responsePage = resolvedPage == null ? 0 : resolvedPage;
        int responseSize = resolvedSize == null ? items.size() : resolvedSize;
        return new DecisionListResponse(owner.fileId(), owner.employeeId(), items, responsePage, responseSize, total);
    }

    /** API-065: HR 전체 판정 이력 목록 조회 (다조건 필터 + 페이지네이션). */
    @Transactional(readOnly = true)
    public HrDecisionListResponse listAllDecisions(
            DecisionStatus status,
            String rawEntityType,
            DecisionMethod method,
            String employeeId,
            String query,
            boolean latestOnly,
            String rawFrom,
            String rawTo,
            int page,
            int size
    ) {
        validatePagination(page, size);
        StandardEntityType entityType = parseOptionalEntityType(rawEntityType);
        Instant from = parseOptionalInstant("from", rawFrom, false);
        Instant to = parseOptionalInstant("to", rawTo, true);
        if (from != null && to != null && from.isAfter(to)) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "조회 시작 시각(from)은 종료 시각(to)보다 늦을 수 없습니다."
            );
        }

        String normalizedEmployeeId = (employeeId == null || employeeId.isBlank()) ? null : employeeId.trim();
        DecisionSearchFilter filter = new DecisionSearchFilter(
                null,
                normalizedEmployeeId,
                status,
                entityType,
                method,
                query,
                latestOnly,
                from,
                to
        );
        List<DecisionItem> items = resultRepository.findDecisions(filter, page, size);
        long total = resultRepository.countDecisions(filter);
        return new HrDecisionListResponse(items, page, size, total);
    }

    private ProfileFileRepository.FileOwnerRef requireAccessibleFile(Jwt principal, String fileId) {
        ProfileFileRepository.FileOwnerRef owner = profileFileRepository.findFileOwner(fileId)
                .orElseThrow(() -> ProfileFileException.notFound(fileId));
        ProfileAccessScope.Scope scope = accessScope.resolve(principal);
        if (!scope.allows(owner.employeeId())) {
            throw ProfileFileException.forbidden("해당 구성원의 경력 파일에 접근할 권한이 없습니다.");
        }
        return owner;
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw ProfileFileException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하이어야 합니다."
            );
        }
    }

    private static Instant parseOptionalInstant(String paramName, String raw, boolean endOfDayIfDateOnly) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
            // 날짜만 전달된 경우(YYYY-MM-DD) UTC 하루 시작/종료 시각으로 보정한다.
        }
        try {
            LocalDate date = LocalDate.parse(trimmed);
            return endOfDayIfDateOnly
                    ? date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1_000L)
                    : date.atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeParseException e) {
            throw ProfileFileException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    paramName + " 시각 형식이 올바르지 않습니다(ISO-8601 필요): " + raw
            );
        }
    }

    private static StandardEntityType parseOptionalEntityType(String rawEntityType) {
        if (rawEntityType == null || rawEntityType.isBlank()) {
            return null;
        }
        String normalized = rawEntityType.trim().toUpperCase(Locale.ROOT);
        if ("CERT_NAME".equals(normalized)) {
            return StandardEntityType.CERTIFICATION;
        }
        for (StandardEntityType value : StandardEntityType.values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        throw ProfileFileException.badRequest(
                "CLIENT_VALIDATION_ERROR",
                "지원하지 않는 엔티티 유형(entityType)입니다: " + rawEntityType
        );
    }
}
