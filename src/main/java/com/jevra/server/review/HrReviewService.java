package com.jevra.server.review;

import com.jevra.server.profile.DecisionStatus;
import com.jevra.server.profile.ProfileAccessScope;
import com.jevra.server.profile.ReviewClusterStatus;
import com.jevra.server.profile.dto.DecisionCandidateItem;
import com.jevra.server.review.dto.ClusterMentionItem;
import com.jevra.server.review.dto.DecisionDetailResponse;
import com.jevra.server.review.dto.DecisionHistoryItem;
import com.jevra.server.review.dto.DecisionHistoryResponse;
import com.jevra.server.review.dto.NewStandardEntityInput;
import com.jevra.server.review.dto.PendingReviewItem;
import com.jevra.server.review.dto.PendingReviewListResponse;
import com.jevra.server.review.dto.ResolveReviewClusterRequest;
import com.jevra.server.review.dto.ResolveReviewClusterResponse;
import com.jevra.server.review.dto.ReviewClusterDetailResponse;
import com.jevra.server.review.dto.ReviewClusterListResponse;
import com.jevra.server.review.dto.ReviewClusterStatusSummary;
import com.jevra.server.review.dto.ReviewClusterSummaryItem;
import com.jevra.server.review.dto.ReviewDecisionRequest;
import com.jevra.server.review.dto.ReviewDecisionResponse;
import com.jevra.server.standard.AiStandardsRefreshClient;
import com.jevra.server.standard.LookupKeys;
import com.jevra.server.standard.StandardEntityRepository;
import com.jevra.server.standard.StandardEntityType;
import com.jevra.server.standard.StandardEntityValidator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * HR 정규화 묶음 검토·확정(승인·정정·신규 표준 등록·대상 밖 제외), 개별 판정 검토·정정·철회·공식 관계 승인,
 * 판정 이력 조회, AI-002/AI-005 연동 및 확정 경력 반영·#56 훅 호출 서비스 (#65, JEV-135).
 */
@Service
public class HrReviewService {

    private static final Logger log = LoggerFactory.getLogger(HrReviewService.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> VALID_HR_REASONS = Set.of("NEW", "UNDECIDABLE", "LOW_CONFIDENCE", "ERROR");
    private static final Set<String> VALID_CLIENT_KINDS = Set.of("FINAL_CUSTOMER", "CONTRACTING_PARTY");
    private static final Set<StandardEntityType> OFFICIAL_RELATION_TYPES =
            Set.of(StandardEntityType.CLIENT, StandardEntityType.DOMAIN, StandardEntityType.SKILL);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final HrReviewRepository reviewRepository;
    private final StandardEntityRepository standardEntityRepository;
    private final StandardEntityValidator standardValidator;
    private final ConfirmedCareerProjector careerProjector;
    private final ConfirmedCareerHook confirmedCareerHook;
    private final AiHrDecisionClient aiHrDecisionClient;
    private final AiStandardsRefreshClient aiStandardsRefreshClient;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public HrReviewService(
            HrReviewRepository reviewRepository,
            StandardEntityRepository standardEntityRepository,
            StandardEntityValidator standardValidator,
            ConfirmedCareerProjector careerProjector,
            ConfirmedCareerHook confirmedCareerHook,
            AiHrDecisionClient aiHrDecisionClient,
            AiStandardsRefreshClient aiStandardsRefreshClient,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.reviewRepository = reviewRepository;
        this.standardEntityRepository = standardEntityRepository;
        this.standardValidator = standardValidator;
        this.careerProjector = careerProjector;
        this.confirmedCareerHook = confirmedCareerHook;
        this.aiHrDecisionClient = aiHrDecisionClient;
        this.aiStandardsRefreshClient = aiStandardsRefreshClient;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    // =========================================================
    // 1. 묶음 검토 조회 (API-027, API-028)
    // =========================================================

    @Transactional(readOnly = true)
    public ReviewClusterListResponse listClusters(
            ReviewClusterStatus status,
            String rawEntityType,
            String q,
            int page,
            int size
    ) {
        validatePagination(page, size);
        StandardEntityType entityType = parseOptionalEntityType(rawEntityType);

        List<ReviewClusterSummaryItem> items = reviewRepository.findClusters(status, entityType, q, page, size);
        long total = reviewRepository.countClusters(status, entityType, q);
        ReviewClusterStatusSummary summary = reviewRepository.summarizeClusters(entityType, q);
        return new ReviewClusterListResponse(items, summary, page, size, total);
    }

    @Transactional(readOnly = true)
    public ReviewClusterDetailResponse getClusterDetail(String clusterId) {
        HrReviewRepository.ClusterHeader header = reviewRepository.findClusterHeader(clusterId)
                .orElseThrow(() -> ReviewException.notFound(
                        "REVIEW_CLUSTER_NOT_FOUND",
                        "존재하지 않는 검토 묶음입니다: " + clusterId
                ));

        List<ClusterMentionItem> mentions = reviewRepository.findClusterMentions(clusterId);
        List<String> fileIds = mentions.stream()
                .map(ClusterMentionItem::fileId)
                .distinct()
                .toList();
        List<DecisionCandidateItem> aggregatedSuggestions = aggregateSuggestions(mentions);

        return new ReviewClusterDetailResponse(
                header.clusterId(),
                header.entityType(),
                header.clusterKey(),
                header.representativeText(),
                header.mentionCount(),
                header.employeeCount(),
                header.status(),
                header.resolvedStandardId(),
                header.resolvedStandardName(),
                header.resolvedByUserId(),
                header.resolvedByName(),
                header.resolvedAt(),
                header.version(),
                aggregatedSuggestions,
                fileIds,
                mentions
        );
    }

    // =========================================================
    // 2. 묶음 일괄 처리 (POST /api/v1/review-clusters/{clusterId}/resolve)
    // =========================================================

    public ResolveReviewClusterResponse resolveCluster(
            String clusterId,
            ResolveReviewClusterRequest request,
            Jwt principal
    ) {
        if (request == null || request.action() == null) {
            throw ReviewException.badRequest("CLIENT_VALIDATION_ERROR", "action은 필수입니다.");
        }
        if (request.expectedVersion() == null || request.expectedVersion() < 1) {
            throw ReviewException.badRequest("CLIENT_VALIDATION_ERROR", "expectedVersion(1 이상)은 필수입니다.");
        }
        HrReviewAction action = request.action();
        if (action == HrReviewAction.WITHDRAW) {
            throw ReviewException.badRequest(
                    "INVALID_REVIEW_ACTION",
                    "묶음 일괄 처리에서는 WITHDRAW를 지원하지 않습니다. 개별 판정 API를 사용해 주세요."
            );
        }
        String reason = validateReason(action, request.reason());
        long hrUserId = ProfileAccessScope.extractUserId(principal);

        ClusterResolveTxResult txResult = transactionTemplate.execute(tx -> {
            HrReviewRepository.LockedCluster cluster = reviewRepository.lockClusterForUpdate(clusterId)
                    .orElseThrow(() -> ReviewException.notFound(
                            "REVIEW_CLUSTER_NOT_FOUND",
                            "존재하지 않는 검토 묶음입니다: " + clusterId
                    ));
            if (cluster.version() != request.expectedVersion()) {
                throw ReviewException.conflict(
                        "REVIEW_CLUSTER_VERSION_CONFLICT",
                        "다른 사용자가 이미 묶음을 수정했습니다. 최신 상태를 다시 불러와 주세요.",
                        Map.of("currentVersion", cluster.version())
                );
            }
            if (cluster.status() != ReviewClusterStatus.PENDING) {
                throw ReviewException.conflict(
                        "REVIEW_CLUSTER_ALREADY_RESOLVED",
                        "이미 처리 완료된 검토 묶음입니다: " + cluster.status(),
                        Map.of("currentStatus", cluster.status().name())
                );
            }

            List<HrReviewRepository.LockedDecision> pendingDecisions =
                    reviewRepository.lockClusterPendingDecisions(clusterId);
            if (pendingDecisions.isEmpty()) {
                throw ReviewException.conflict(
                        "REVIEW_CLUSTER_EMPTY",
                        "묶음 내에 검토 대기 중인 판정이 없습니다."
                );
            }

            String actorName = reviewRepository.findUserName(hrUserId);
            TargetStandard resolved = resolveTargetStandard(
                    cluster.entityType(),
                    action,
                    request.standardId(),
                    request.newEntity()
            );

            DecisionStatus nextDecisionStatus =
                    action == HrReviewAction.EXCLUDE ? DecisionStatus.EXCLUDED : DecisionStatus.HR_CONFIRMED;
            ReviewClusterStatus nextClusterStatus =
                    action == HrReviewAction.EXCLUDE ? ReviewClusterStatus.EXCLUDED : ReviewClusterStatus.CONFIRMED;

            Set<String> affectedFileIds = new TreeSet<>();
            List<AiSubmissionCandidate> aiCandidates = new ArrayList<>(pendingDecisions.size());
            String firstNewDecisionId = null;

            for (HrReviewRepository.LockedDecision old : pendingDecisions) {
                reviewRepository.deactivateDecision(old.id());
                String newDecisionId = newId("dec");
                if (firstNewDecisionId == null) {
                    firstNewDecisionId = newDecisionId;
                }
                reviewRepository.insertHrDecision(
                        newDecisionId,
                        old,
                        nextDecisionStatus,
                        null,
                        resolved.standardId(),
                        reason,
                        hrUserId,
                        null,
                        null
                );
                affectedFileIds.add(old.fileId());
                aiCandidates.add(new AiSubmissionCandidate(
                        newDecisionId,
                        old,
                        action == HrReviewAction.EXCLUDE ? "EXCLUDED" : resolved.standardId(),
                        actorName
                ));
            }

            // 동일 트랜잭션 내 별칭 동기화
            String catalogVersion = resolved.catalogVersion();
            String aliasId = null;
            if (action.confirmsStandard()) {
                ClusterKeyParts keyParts = parseClusterKey(cluster.clusterKey(), cluster.representativeText());
                if (!keyParts.lookupKey().isEmpty()) {
                    reviewRepository.deactivateActiveAliasByKey(
                            cluster.entityType(), keyParts.lookupKey(), keyParts.contextKey()
                    );
                    aliasId = "AL-" + UUID.randomUUID();
                    reviewRepository.insertHrAlias(
                            aliasId,
                            cluster.entityType(),
                            resolved.standardId(),
                            cluster.representativeText(),
                            keyParts.lookupKey(),
                            keyParts.contextKey(),
                            firstNewDecisionId,
                            clusterId
                    );
                    catalogVersion = standardEntityRepository.bumpCatalogVersion();
                }
            } else {
                int deactivated = reviewRepository.deactivateAliasesByClusterId(clusterId);
                if (deactivated > 0) {
                    catalogVersion = standardEntityRepository.bumpCatalogVersion();
                }
            }

            int nextVersion = reviewRepository.updateClusterResolved(
                    clusterId, nextClusterStatus, resolved.standardId(), hrUserId
            );
            reviewRepository.refreshClusterCounts(clusterId);

            // 영향 파일 중 검토 대기 건이 0이 된 파일은 확정 경력 테이블 반영 + COMPLETED 전이
            List<ConfirmedCareerHook.ConfirmedCareerEvent> completedEvents = new ArrayList<>();
            for (String fileId : affectedFileIds) {
                careerProjector.projectAndCompleteIfReady(fileId).ifPresent(completedEvents::add);
            }

            String resolvedStandardName = resolved.standardId() == null
                    ? null
                    : reviewRepository.findStandardName(cluster.entityType(), resolved.standardId());

            return new ClusterResolveTxResult(
                    new ResolveReviewClusterResponse(
                            clusterId,
                            nextClusterStatus,
                            resolved.standardId(),
                            resolvedStandardName,
                            nextVersion,
                            pendingDecisions.size(),
                            aliasId,
                            completedEvents.stream().map(ConfirmedCareerHook.ConfirmedCareerEvent::fileId).toList(),
                            catalogVersion
                    ),
                    catalogVersion,
                    aiCandidates,
                    clusterId,
                    completedEvents
            );
        });

        if (txResult == null) {
            throw new IllegalStateException("묶음 일괄 처리 결과가 비어 있습니다.");
        }

        // 커밋 후 외부 연동: AI-005 표준 갱신 → AI-002 HR 확정 전달 및 추가 aliases[] 반영 → #56 그래프 훅
        runPostCommitIntegrations(
                txResult.catalogVersion(),
                txResult.aiCandidates(),
                txResult.clusterId(),
                txResult.completedEvents()
        );
        return txResult.response();
    }

    // =========================================================
    // 3. 개별 검토 대기 목록 / 판정 상세 / 이력 조회
    // =========================================================

    @Transactional(readOnly = true)
    public PendingReviewListResponse listPendingReviews(
            String rawEntityType,
            String hrReason,
            String employeeId,
            String fileId,
            int page,
            int size
    ) {
        validatePagination(page, size);
        StandardEntityType entityType = parseOptionalEntityType(rawEntityType);
        String normalizedHrReason = blankToNull(hrReason);
        if (normalizedHrReason != null && !VALID_HR_REASONS.contains(normalizedHrReason)) {
            throw ReviewException.badRequest(
                    "INVALID_HR_REASON",
                    "유효하지 않은 hrReason입니다: " + normalizedHrReason
            );
        }

        List<PendingReviewItem> items = reviewRepository.findPendingReviews(
                entityType, normalizedHrReason, blankToNull(employeeId), blankToNull(fileId), page, size
        );
        long total = reviewRepository.countPendingReviews(
                entityType, normalizedHrReason, blankToNull(employeeId), blankToNull(fileId)
        );
        return new PendingReviewListResponse(items, page, size, total);
    }

    @Transactional(readOnly = true)
    public DecisionDetailResponse getDecisionDetail(String decisionId) {
        return reviewRepository.findDecisionDetail(decisionId)
                .orElseThrow(() -> ReviewException.notFound(
                        "DECISION_NOT_FOUND",
                        "존재하지 않는 판정입니다: " + decisionId
                ));
    }

    @Transactional(readOnly = true)
    public DecisionHistoryResponse getDecisionHistory(String decisionId) {
        HrReviewRepository.DecisionAnchor anchor = reviewRepository.findDecisionAnchor(decisionId)
                .orElseThrow(() -> ReviewException.notFound(
                        "DECISION_NOT_FOUND",
                        "존재하지 않는 판정입니다: " + decisionId
                ));
        List<DecisionHistoryItem> items = reviewRepository.findDecisionHistoryByAnchor(anchor);
        return new DecisionHistoryResponse(
                anchor.decisionId(),
                anchor.fileId(),
                anchor.employeeId(),
                anchor.entityType(),
                anchor.rawText(),
                items
        );
    }

    // =========================================================
    // 4. 개별 판정 검토·정정·철회·공식 관계 승인 (POST /api/v1/decisions/{decisionId}/reviews)
    // =========================================================

    public ReviewDecisionResponse reviewDecision(
            String decisionId,
            ReviewDecisionRequest request,
            Jwt principal
    ) {
        if (request == null || request.action() == null) {
            throw ReviewException.badRequest("CLIENT_VALIDATION_ERROR", "action은 필수입니다.");
        }
        HrReviewAction action = request.action();
        String reason = validateReason(action, request.reason());
        long hrUserId = ProfileAccessScope.extractUserId(principal);

        DecisionReviewTxResult txResult = transactionTemplate.execute(tx -> {
            // resolveCluster와 동일한 락 순서(review_cluster -> decision_log)를 보장해 동시 요청 교착을 방지한다.
            reviewRepository.findReviewClusterIdByDecisionId(decisionId)
                    .ifPresent(reviewRepository::lockClusterForUpdate);

            HrReviewRepository.LockedDecision old = reviewRepository.lockDecisionForUpdate(decisionId)
                    .orElseThrow(() -> ReviewException.notFound(
                            "DECISION_NOT_FOUND",
                            "존재하지 않는 판정입니다: " + decisionId
                    ));
            if (!old.isLatest()) {
                throw ReviewException.conflict(
                        "DECISION_ALREADY_SUPERSEDED",
                        "이미 후속 판정으로 대체된 판정입니다. 최신 판정 ID로 다시 요청해 주세요."
                );
            }

            if (action == HrReviewAction.WITHDRAW) {
                return handleWithdrawInTx(old, reason, hrUserId);
            }

            OfficialRelationSpec officialSpec = validateOfficialRelation(old.entityType(), action, request);
            TargetStandard resolved = resolveTargetStandard(
                    old.entityType(),
                    action,
                    request.standardId(),
                    request.newEntity()
            );

            DecisionStatus nextStatus =
                    action == HrReviewAction.EXCLUDE ? DecisionStatus.EXCLUDED : DecisionStatus.HR_CONFIRMED;

            reviewRepository.deactivateDecision(old.id());
            String newDecisionId = newId("dec");
            reviewRepository.insertHrDecision(
                    newDecisionId,
                    old,
                    nextStatus,
                    null,
                    resolved.standardId(),
                    reason,
                    hrUserId,
                    officialSpec.projectId(),
                    officialSpec.clientKind()
            );

            String catalogVersion = resolved.catalogVersion();

            // 이전 HR 판정에 연결됐던 별칭·공식 관계 정리 (정정/제외 시 기존 활성 별칭 함께 갱신)
            if (old.status() == DecisionStatus.HR_CONFIRMED) {
                int deactivatedOld = reviewRepository.deactivateAliasesByDecisionId(old.id());
                if (deactivatedOld > 0) {
                    catalogVersion = standardEntityRepository.bumpCatalogVersion();
                }
                if (old.approvedProjectId() != null) {
                    reviewRepository.deactivateOfficialRelationsByDecisionId(old.id());
                }
            }

            // 동일 트랜잭션 내 별칭 동기화
            String aliasId = null;
            if (action.confirmsStandard() && request.shouldSyncAlias()) {
                AliasKeyParts keyParts = deriveAliasKeys(old);
                if (!keyParts.lookupKey().isEmpty()) {
                    reviewRepository.deactivateActiveAliasByKey(
                            old.entityType(), keyParts.lookupKey(), keyParts.contextKey()
                    );
                    aliasId = "AL-" + UUID.randomUUID();
                    reviewRepository.insertHrAlias(
                            aliasId,
                            old.entityType(),
                            resolved.standardId(),
                            old.rawText().trim(),
                            keyParts.lookupKey(),
                            keyParts.contextKey(),
                            newDecisionId,
                            old.reviewClusterId()
                    );
                    catalogVersion = standardEntityRepository.bumpCatalogVersion();
                }
            }

            // 공식 프로젝트 관계 승인 (project_client / project_domain / project_skill)
            if (officialSpec.approved()) {
                insertOfficialRelation(old, newDecisionId, resolved.standardId(), officialSpec);
            }

            // 묶음에 속한 판정이면 묶음 카운트·완료 상태 동기화
            if (old.reviewClusterId() != null) {
                reviewRepository.refreshClusterCounts(old.reviewClusterId());
                if (reviewRepository.countPendingInCluster(old.reviewClusterId()) == 0L) {
                    boolean hasConfirmed = reviewRepository.countConfirmedInCluster(old.reviewClusterId()) > 0L;
                    ReviewClusterStatus clusterStatus =
                            hasConfirmed ? ReviewClusterStatus.CONFIRMED : ReviewClusterStatus.EXCLUDED;
                    String clusterStandardId = hasConfirmed
                            ? (resolved.standardId() != null
                                    ? resolved.standardId()
                                    : reviewRepository.findRepresentativeConfirmedStandardId(old.reviewClusterId()))
                            : null;
                    reviewRepository.updateClusterResolved(
                            old.reviewClusterId(),
                            clusterStatus,
                            clusterStandardId,
                            hrUserId
                    );
                }
            }

            // 파일 내 모든 검토 대기 건 해소 시 확정 경력 테이블 투영 + COMPLETED 전이
            List<ConfirmedCareerHook.ConfirmedCareerEvent> completedEvents = new ArrayList<>();
            careerProjector.projectAndCompleteIfReady(old.fileId()).ifPresent(completedEvents::add);

            String standardName = resolved.standardId() == null
                    ? null
                    : reviewRepository.findStandardName(old.entityType(), resolved.standardId());
            String actorName = reviewRepository.findUserName(hrUserId);

            List<AiSubmissionCandidate> aiCandidates = List.of(new AiSubmissionCandidate(
                    newDecisionId,
                    old,
                    action == HrReviewAction.EXCLUDE ? "EXCLUDED" : resolved.standardId(),
                    actorName
            ));

            return new DecisionReviewTxResult(
                    new ReviewDecisionResponse(
                            newDecisionId,
                            old.id(),
                            nextStatus,
                            resolved.standardId(),
                            standardName,
                            officialSpec.approved(),
                            officialSpec.projectId(),
                            officialSpec.clientKind(),
                            aliasId,
                            !completedEvents.isEmpty(),
                            catalogVersion
                    ),
                    catalogVersion,
                    aiCandidates,
                    old.reviewClusterId(),
                    completedEvents
            );
        });

        if (txResult == null) {
            throw new IllegalStateException("개별 판정 검토 결과가 비어 있습니다.");
        }

        runPostCommitIntegrations(
                txResult.catalogVersion(),
                txResult.aiCandidates(),
                txResult.clusterId(),
                txResult.completedEvents()
        );
        return txResult.response();
    }

    private DecisionReviewTxResult handleWithdrawInTx(
            HrReviewRepository.LockedDecision old,
            String reason,
            long hrUserId
    ) {
        if (old.status() != DecisionStatus.HR_CONFIRMED && old.status() != DecisionStatus.EXCLUDED) {
            throw ReviewException.conflict(
                    "DECISION_INVALID_STATE",
                    "철회(WITHDRAW)는 HR_CONFIRMED 또는 EXCLUDED 상태의 판정에서만 수행할 수 있습니다: " + old.status()
            );
        }

        reviewRepository.deactivateDecision(old.id());
        String newDecisionId = newId("dec");
        String restoredHrReason = old.hrReason() != null ? old.hrReason() : "UNDECIDABLE";
        reviewRepository.insertHrDecision(
                newDecisionId,
                old,
                DecisionStatus.REVIEW_REQUIRED,
                restoredHrReason,
                null,
                reason,
                hrUserId,
                null,
                null
        );

        String catalogVersion = null;
        int deactivatedAliases = reviewRepository.deactivateAliasesByDecisionId(old.id());
        if (old.reviewClusterId() != null) {
            deactivatedAliases += reviewRepository.deactivateAliasesByClusterId(old.reviewClusterId());
        }
        if (deactivatedAliases > 0) {
            catalogVersion = standardEntityRepository.bumpCatalogVersion();
        }
        reviewRepository.deactivateOfficialRelationsByDecisionId(old.id());

        if (old.reviewClusterId() != null) {
            reviewRepository.reopenCluster(old.reviewClusterId());
            reviewRepository.refreshClusterCounts(old.reviewClusterId());
        }
        if (reviewRepository.revertFileToReviewRequiredIfCompleted(old.fileId())) {
            careerProjector.deactivateFactsBySourceFile(old.fileId());
        }

        return new DecisionReviewTxResult(
                new ReviewDecisionResponse(
                        newDecisionId,
                        old.id(),
                        DecisionStatus.REVIEW_REQUIRED,
                        null,
                        null,
                        false,
                        null,
                        null,
                        null,
                        false,
                        catalogVersion
                ),
                catalogVersion,
                List.of(),
                old.reviewClusterId(),
                List.of()
        );
    }

    // =========================================================
    // 5. 커밋 후 외부 연동 (AI-005, AI-002, #56 Hook)
    // =========================================================

    private void runPostCommitIntegrations(
            String catalogVersion,
            List<AiSubmissionCandidate> aiCandidates,
            String clusterId,
            List<ConfirmedCareerHook.ConfirmedCareerEvent> completedEvents
    ) {
        if (catalogVersion != null) {
            aiStandardsRefreshClient.notifyRefresh(catalogVersion);
        }

        if (aiCandidates != null && !aiCandidates.isEmpty()) {
            List<AiHrDecisionClient.AiHrDecisionItem> payloadItems = aiCandidates.stream()
                    .map(c -> new AiHrDecisionClient.AiHrDecisionItem(
                            buildAiMentionMap(c.base()),
                            c.aiDecision(),
                            c.actorName()
                    ))
                    .toList();
            AiHrDecisionClient.AiHrDecisionResponse aiResponse = aiHrDecisionClient.submitDecisions(payloadItems);
            syncExtraAliasesFromAi(aiResponse, aiCandidates, clusterId);
        }

        if (completedEvents != null) {
            for (ConfirmedCareerHook.ConfirmedCareerEvent event : completedEvents) {
                try {
                    confirmedCareerHook.onCareerConfirmed(event);
                } catch (RuntimeException e) {
                    log.warn("확정 경력 후속 훅(#56) 실행 실패 — PostgreSQL 확정은 유지됨 (fileId={}, employeeId={}, reason={})",
                            event.fileId(), event.employeeId(), e.getMessage());
                }
            }
        }
    }

    /**
     * AI-002 응답의 {@code aliases[]} 중 BE에서 아직 등록되지 않은 추가 문맥 키 별칭이 있으면
     * 안전하게 {@code entity_alias}에 보강 저장한다.
     */
    private void syncExtraAliasesFromAi(
            AiHrDecisionClient.AiHrDecisionResponse aiResponse,
            List<AiSubmissionCandidate> candidates,
            String clusterId
    ) {
        if (aiResponse == null || aiResponse.aliases().isEmpty()) {
            return;
        }
        Map<String, AiSubmissionCandidate> byMentionId = new LinkedHashMap<>();
        for (AiSubmissionCandidate c : candidates) {
            byMentionId.put(c.base().mentionId(), c);
        }

        List<AiHrDecisionClient.SyncedAlias> toInsert = new ArrayList<>();
        for (AiHrDecisionClient.SyncedAlias alias : aiResponse.aliases()) {
            if (alias == null || "EXCLUDED".equalsIgnoreCase(alias.standardId())) {
                continue;
            }
            if (alias.lookupKey() == null || alias.lookupKey().isBlank()) {
                continue;
            }
            AiSubmissionCandidate matched = byMentionId.get(alias.mentionId());
            if (matched == null || "EXCLUDED".equals(matched.aiDecision())) {
                continue;
            }
            StandardEntityType type = matched.base().entityType();
            if (!standardValidator.exists(type, alias.standardId())) {
                continue;
            }
            if (!alias.standardId().equals(matched.aiDecision())) {
                continue;
            }
            toInsert.add(alias);
        }
        if (toInsert.isEmpty()) {
            return;
        }

        String bumpedVersion = transactionTemplate.execute(tx -> {
            boolean insertedAny = false;
            for (AiHrDecisionClient.SyncedAlias alias : toInsert) {
                AiSubmissionCandidate matched = byMentionId.get(alias.mentionId());
                if (matched == null) {
                    continue;
                }
                StandardEntityType type = matched.base().entityType();
                String lookupKey = alias.lookupKey().trim();
                String contextKey = alias.contextKey() == null ? "" : alias.contextKey().trim();
                var existing = reviewRepository.findActiveAliasByKey(type, lookupKey, contextKey);
                if (existing.isPresent()) {
                    continue;
                }
                String aliasText = (alias.aliasText() == null || alias.aliasText().isBlank())
                        ? matched.base().rawText().trim()
                        : alias.aliasText().trim();
                try {
                    reviewRepository.insertHrAlias(
                            "AL-" + UUID.randomUUID(),
                            type,
                            alias.standardId(),
                            aliasText,
                            lookupKey,
                            contextKey,
                            matched.newDecisionId(),
                            clusterId
                    );
                    insertedAny = true;
                } catch (DuplicateKeyException ignored) {
                    // 동시 요청으로 이미 등록된 경우 무시
                }
            }
            return insertedAny ? standardEntityRepository.bumpCatalogVersion() : null;
        });

        if (bumpedVersion != null) {
            aiStandardsRefreshClient.notifyRefresh(bumpedVersion);
        }
    }

    // =========================================================
    // 6. 검증 · 키 계산 헬퍼
    // =========================================================

    private TargetStandard resolveTargetStandard(
            StandardEntityType entityType,
            HrReviewAction action,
            String rawStandardId,
            NewStandardEntityInput newEntity
    ) {
        if (action == HrReviewAction.EXCLUDE) {
            return new TargetStandard(null, null);
        }
        if (action == HrReviewAction.NEW_STANDARD) {
            if (newEntity == null || newEntity.name() == null || newEntity.name().isBlank()) {
                throw ReviewException.badRequest(
                        "CLIENT_VALIDATION_ERROR",
                        "신규 표준 등록(NEW_STANDARD) 시 newEntity.name은 필수입니다."
                );
            }
            StandardEntityRepository.CreatedStandardEntity created =
                    standardEntityRepository.create(entityType, newEntity.name(), newEntity.attributes());
            return new TargetStandard(created.item().standardId(), created.catalogVersion());
        }

        String standardId = blankToNull(rawStandardId);
        if (standardId == null) {
            throw ReviewException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    action.name() + " 처리 시 standardId는 필수입니다."
            );
        }
        if (!standardValidator.exists(entityType, standardId)) {
            throw ReviewException.unprocessableEntity(
                    "STANDARD_ENTITY_NOT_FOUND",
                    "존재하지 않거나 형식이 올바르지 않은 표준 엔티티입니다: " + entityType.name() + "/" + standardId
            );
        }
        return new TargetStandard(standardId, null);
    }

    private OfficialRelationSpec validateOfficialRelation(
            StandardEntityType entityType,
            HrReviewAction action,
            ReviewDecisionRequest request
    ) {
        if (!request.shouldApproveOfficialRelation()) {
            return OfficialRelationSpec.none();
        }
        if (!action.confirmsStandard()) {
            throw ReviewException.unprocessableEntity(
                    "INVALID_OFFICIAL_RELATION",
                    "공식 프로젝트 관계 승인은 HR 확정(APPROVE/OVERRIDE/NEW_STANDARD)에서만 가능합니다."
            );
        }
        if (!OFFICIAL_RELATION_TYPES.contains(entityType)) {
            throw ReviewException.unprocessableEntity(
                    "INVALID_OFFICIAL_RELATION",
                    "공식 프로젝트 관계 승인은 CLIENT, DOMAIN, SKILL 유형에서만 가능합니다: " + entityType.name()
            );
        }
        String projectId = blankToNull(request.approvedProjectId());
        if (projectId == null || !standardValidator.exists(StandardEntityType.PROJECT, projectId)) {
            throw ReviewException.unprocessableEntity(
                    "INVALID_OFFICIAL_RELATION",
                    "유효한 approvedProjectId가 필요합니다: " + request.approvedProjectId()
            );
        }
        String clientKind = blankToNull(request.approvedClientKind());
        if (entityType == StandardEntityType.CLIENT) {
            if (clientKind == null || !VALID_CLIENT_KINDS.contains(clientKind)) {
                throw ReviewException.unprocessableEntity(
                        "INVALID_OFFICIAL_RELATION",
                        "CLIENT 공식 관계 승인 시 approvedClientKind는 FINAL_CUSTOMER 또는 CONTRACTING_PARTY여야 합니다."
                );
            }
        } else if (clientKind != null) {
            throw ReviewException.unprocessableEntity(
                    "INVALID_OFFICIAL_RELATION",
                    entityType.name() + " 공식 관계 승인에서는 approvedClientKind를 지정할 수 없습니다."
            );
        }
        return new OfficialRelationSpec(true, projectId, clientKind);
    }

    private void insertOfficialRelation(
            HrReviewRepository.LockedDecision old,
            String newDecisionId,
            String targetStandardId,
            OfficialRelationSpec spec
    ) {
        switch (old.entityType()) {
            case CLIENT -> reviewRepository.insertOfficialProjectClient(
                    spec.projectId(), targetStandardId, spec.clientKind(), newDecisionId, old.fileId()
            );
            case DOMAIN -> reviewRepository.insertOfficialProjectDomain(
                    spec.projectId(), targetStandardId, newDecisionId, old.fileId()
            );
            case SKILL -> {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("sourceRowId", old.sourceRowId());
                evidence.put("decisionId", newDecisionId);
                evidence.put("rawText", old.rawText());
                reviewRepository.insertOfficialProjectSkill(
                        spec.projectId(),
                        targetStandardId,
                        objectMapper.writeValueAsString(evidence),
                        newDecisionId,
                        old.fileId()
                );
            }
            default -> throw ReviewException.unprocessableEntity(
                    "INVALID_OFFICIAL_RELATION",
                    "공식 관계 승인을 지원하지 않는 유형입니다: " + old.entityType()
            );
        }
    }

    private Map<String, Object> buildAiMentionMap(HrReviewRepository.LockedDecision base) {
        Map<String, Object> payload = parseJsonMap(base.mentionPayloadJson());
        if (!payload.isEmpty() && payload.containsKey("type") && payload.containsKey("key")) {
            Map<String, Object> copy = new LinkedHashMap<>(payload);
            copy.putIfAbsent("mentionId", base.mentionId());
            copy.putIfAbsent("raw", base.rawText());
            copy.putIfAbsent("context", Map.of());
            return copy;
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("mentionId", base.mentionId());
        fallback.put("type", toAiEntityTypeName(base.entityType()));
        fallback.put("raw", base.rawText());
        fallback.put("key", LookupKeys.makeKey(base.rawText()));
        fallback.put("context", extractFallbackContext(base));
        return fallback;
    }

    private Map<String, Object> extractFallbackContext(HrReviewRepository.LockedDecision base) {
        Map<String, Object> cells = parseJsonMap(base.sourceRowCellsJson());
        Map<String, Object> ctx = new LinkedHashMap<>();
        switch (base.entityType()) {
            case MEMBER_SKILL -> {
                String cat = firstString(cells, "category", "기술분류", "카테고리");
                if (cat != null) {
                    ctx.put("category", cat);
                }
            }
            case SKILLSET -> {
                String job = firstString(cells, "job", "직무");
                if (job != null) {
                    ctx.put("job", job);
                }
            }
            case TEAM -> {
                String start = firstString(cells, "start", "start_date", "startDate", "시작일");
                if (start != null) {
                    ctx.put("start", start);
                }
            }
            default -> {
            }
        }
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private AliasKeyParts deriveAliasKeys(HrReviewRepository.LockedDecision decision) {
        Map<String, Object> payload = parseJsonMap(decision.mentionPayloadJson());
        String lookupKey = firstString(payload, "key");
        if (lookupKey == null || lookupKey.isBlank()) {
            lookupKey = LookupKeys.makeKey(decision.rawText());
        }
        Map<String, Object> ctx = payload.get("context") instanceof Map<?, ?> m
                ? (Map<String, Object>) m
                : extractFallbackContext(decision);

        String contextKey = switch (decision.entityType()) {
            case MEMBER_SKILL -> LookupKeys.makeKey(firstString(ctx, "category"));
            case SKILLSET -> LookupKeys.makeKey(firstString(ctx, "job"));
            case TEAM -> {
                String start = firstString(ctx, "start");
                yield (start != null && start.length() >= 4) ? start.substring(0, 4) : "";
            }
            default -> "";
        };
        return new AliasKeyParts(lookupKey == null ? "" : lookupKey, contextKey == null ? "" : contextKey);
    }

    private static ClusterKeyParts parseClusterKey(String clusterKey, String representativeText) {
        String baseKey = clusterKey == null ? "" : clusterKey.trim();
        String contextKey = "";
        int sep = baseKey.indexOf('|');
        if (sep >= 0) {
            contextKey = baseKey.substring(sep + 1).trim();
            baseKey = baseKey.substring(0, sep).trim();
        }
        if (baseKey.isEmpty() || "_blank_".equals(baseKey)) {
            baseKey = LookupKeys.makeKey(representativeText);
        }
        return new ClusterKeyParts(baseKey, contextKey);
    }

    private static String toAiEntityTypeName(StandardEntityType type) {
        return type == StandardEntityType.CERTIFICATION ? "CERT_NAME" : type.name();
    }

    private static List<DecisionCandidateItem> aggregateSuggestions(List<ClusterMentionItem> mentions) {
        Map<String, DecisionCandidateItem> byStd = new LinkedHashMap<>();
        for (ClusterMentionItem mention : mentions) {
            if (mention.suggestions() == null) {
                continue;
            }
            for (DecisionCandidateItem item : mention.suggestions()) {
                if (item == null || item.standardId() == null) {
                    continue;
                }
                byStd.merge(item.standardId(), item, (a, b) -> {
                    double pa = a.probability() == null ? -1.0 : a.probability();
                    double pb = b.probability() == null ? -1.0 : b.probability();
                    return pb > pa ? b : a;
                });
            }
        }
        return byStd.values().stream()
                .sorted(Comparator.comparingDouble((DecisionCandidateItem c) ->
                        c.probability() == null ? -1.0 : c.probability()).reversed()
                        .thenComparing(DecisionCandidateItem::standardId))
                .limit(10)
                .toList();
    }

    private static String validateReason(HrReviewAction action, String rawReason) {
        String trimmed = blankToNull(rawReason);
        if ((action == HrReviewAction.OVERRIDE
                || action == HrReviewAction.EXCLUDE
                || action == HrReviewAction.WITHDRAW)
                && trimmed == null) {
            throw ReviewException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    action.name() + " 처리 시 사유(reason)는 필수입니다."
            );
        }
        return trimmed;
    }

    private static StandardEntityType parseOptionalEntityType(String raw) {
        String trimmed = blankToNull(raw);
        if (trimmed == null) {
            return null;
        }
        if ("CERT_NAME".equalsIgnoreCase(trimmed)) {
            return StandardEntityType.CERTIFICATION;
        }
        return StandardEntityType.parse(trimmed);
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw ReviewException.badRequest("CLIENT_VALIDATION_ERROR", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ReviewException.badRequest(
                    "CLIENT_VALIDATION_ERROR",
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하이어야 합니다."
            );
        }
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val instanceof String s && !s.isBlank()) {
                return s.trim();
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    private record TargetStandard(String standardId, String catalogVersion) {
    }

    private record OfficialRelationSpec(boolean approved, String projectId, String clientKind) {
        static OfficialRelationSpec none() {
            return new OfficialRelationSpec(false, null, null);
        }
    }

    private record ClusterKeyParts(String lookupKey, String contextKey) {
    }

    private record AliasKeyParts(String lookupKey, String contextKey) {
    }

    private record AiSubmissionCandidate(
            String newDecisionId,
            HrReviewRepository.LockedDecision base,
            String aiDecision,
            String actorName
    ) {
    }

    private record ClusterResolveTxResult(
            ResolveReviewClusterResponse response,
            String catalogVersion,
            List<AiSubmissionCandidate> aiCandidates,
            String clusterId,
            List<ConfirmedCareerHook.ConfirmedCareerEvent> completedEvents
    ) {
    }

    private record DecisionReviewTxResult(
            ReviewDecisionResponse response,
            String catalogVersion,
            List<AiSubmissionCandidate> aiCandidates,
            String clusterId,
            List<ConfirmedCareerHook.ConfirmedCareerEvent> completedEvents
    ) {
    }
}
