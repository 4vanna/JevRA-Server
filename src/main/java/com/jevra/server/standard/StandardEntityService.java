package com.jevra.server.standard;

import com.jevra.server.standard.dto.AliasItem;
import com.jevra.server.standard.dto.AliasListResponse;
import com.jevra.server.standard.dto.CreateAliasRequest;
import com.jevra.server.standard.dto.CreateAliasResponse;
import com.jevra.server.standard.dto.CreateStandardEntityRequest;
import com.jevra.server.standard.dto.CreateStandardEntityResponse;
import com.jevra.server.standard.dto.StandardEntityDetailResponse;
import com.jevra.server.standard.dto.StandardEntityItem;
import com.jevra.server.standard.dto.StandardEntityListResponse;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 표준 엔티티 11종 조회·상세·신규 등록(API-009~011) 및 별칭 조회·추가·비활성화(API-012~014) 서비스.
 *
 * <p>표준 마스터 또는 별칭이 변경되면 PostgreSQL 트랜잭션 커밋 완료 직후
 * {@link AiStandardsRefreshClient#notifyRefresh(String)}로 AI 서버 캐시 갱신을 예약한다.
 * 통지는 별도 스레드에서 나가므로 HR 응답은 AI를 기다리지 않는다.
 */
@Service
public class StandardEntityService {

    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private final StandardEntityRepository entityRepository;
    private final EntityAliasRepository aliasRepository;
    private final StandardEntityValidator validator;
    private final AiStandardsRefreshClient aiRefreshClient;
    private final TransactionTemplate tx;

    public StandardEntityService(
            StandardEntityRepository entityRepository,
            EntityAliasRepository aliasRepository,
            StandardEntityValidator validator,
            AiStandardsRefreshClient aiRefreshClient,
            PlatformTransactionManager transactionManager
    ) {
        this.entityRepository = entityRepository;
        this.aliasRepository = aliasRepository;
        this.validator = validator;
        this.aiRefreshClient = aiRefreshClient;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public StandardEntityListResponse search(String rawType, String q, Integer page, Integer size) {
        StandardEntityType type = StandardEntityType.parse(rawType);
        int resolvedPage = page == null ? DEFAULT_PAGE : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw StandardEntityException.badRequest("INVALID_PAGE", "page는 0 이상이어야 합니다.");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw StandardEntityException.badRequest("INVALID_SIZE", "size는 1 이상 100 이하여야 합니다.");
        }

        StandardEntityRepository.SearchResult result = entityRepository.search(type, q, resolvedPage, resolvedSize);
        return new StandardEntityListResponse(result.items(), resolvedPage, resolvedSize, result.totalElements());
    }

    public StandardEntityDetailResponse getDetail(String rawType, String standardId) {
        StandardEntityType type = StandardEntityType.parse(rawType);
        if (standardId == null || standardId.isBlank() || !type.matchesIdFormat(standardId)) {
            throw StandardEntityException.badRequest(
                    "INVALID_STANDARD_ID",
                    type.name() + " 유형의 standardId 형식이 올바르지 않습니다: " + standardId
            );
        }
        StandardEntityItem item = entityRepository.findById(type, standardId)
                .orElseThrow(() -> StandardEntityException.notFound(
                        "STANDARD_ENTITY_NOT_FOUND",
                        "존재하지 않는 표준 엔티티입니다: " + type.name() + "/" + standardId
                ));
        return new StandardEntityDetailResponse(
                item.type(),
                item.standardId(),
                item.name(),
                item.attributes(),
                item.activeAliasCount()
        );
    }

    public CreateStandardEntityResponse createStandardEntity(CreateStandardEntityRequest request) {
        StandardEntityType type = StandardEntityType.parse(request.type());
        StandardEntityRepository.CreatedStandardEntity created = tx.execute(
                status -> entityRepository.create(type, request.name(), request.attributes())
        );
        if (created == null) {
            throw new IllegalStateException("표준 엔티티 생성 결과가 비어 있습니다.");
        }

        aiRefreshClient.notifyRefresh(created.catalogVersion());

        StandardEntityItem item = created.item();
        return new CreateStandardEntityResponse(
                item.type(),
                item.standardId(),
                item.name(),
                item.attributes(),
                created.catalogVersion()
        );
    }

    public AliasListResponse listAliases(String rawType, String standardId, boolean activeOnly) {
        StandardEntityType type = StandardEntityType.parse(rawType);
        validator.requireExists(type, standardId);
        return new AliasListResponse(type, standardId, aliasRepository.findByTarget(type, standardId, !activeOnly));
    }

    /**
     * API-013: HR 확정 판정({@code decisionId})을 근거로 별칭을 추가한다. 출처는 항상 {@code HR_CONFIRMED}.
     * {@code decisionId}가 {@code decision_log}에 동일 {@code (entity_type, standard_id)}의
     * {@code HR_CONFIRMED} 판정으로 실존하지 않으면 {@code 422 CLIENT_INVALID_REFERENCE}를 반환한다.
     */
    public CreateAliasResponse createAlias(String rawType, String standardId, CreateAliasRequest request) {
        StandardEntityType type = StandardEntityType.parse(rawType);
        String aliasText = request.aliasText().trim();
        String lookupKey = LookupKeys.makeKey(aliasText);
        if (lookupKey.isEmpty()) {
            throw StandardEntityException.badRequest(
                    "INVALID_ALIAS_TEXT",
                    "별칭에 비교할 글자(한글·영문·숫자)가 없습니다: " + aliasText
            );
        }
        String contextKey = request.contextKey() == null ? "" : request.contextKey().trim();
        String decisionId = request.decisionId().trim();
        String source = "HR_CONFIRMED";

        CreatedAliasResult created = tx.execute(status -> {
            validator.requireExists(type, standardId);
            if (!aliasRepository.existsConfirmedDecision(decisionId, type, standardId)) {
                throw StandardEntityException.unprocessableEntity(
                        "CLIENT_INVALID_REFERENCE",
                        "유효한 HR 확정 판정(decisionId)이 아니거나 대상 표준 엔티티와 일치하지 않습니다: " + decisionId
                );
            }
            if (aliasRepository.existsActiveLookupKey(type, lookupKey, contextKey)) {
                throw StandardEntityException.conflict(
                        "ALIAS_ALREADY_EXISTS",
                        "동일한 활성 별칭 키가 이미 등록되어 있습니다: " + lookupKey
                );
            }
            String aliasId = "AL-" + UUID.randomUUID();
            AliasItem alias;
            try {
                alias = aliasRepository.insert(
                        aliasId,
                        type,
                        standardId,
                        aliasText,
                        lookupKey,
                        contextKey,
                        source,
                        null,
                        decisionId,
                        null
                );
            } catch (DuplicateKeyException e) {
                throw StandardEntityException.conflict(
                        "ALIAS_ALREADY_EXISTS",
                        "동일한 활성 별칭 키가 이미 등록되어 있습니다: " + lookupKey
                );
            }
            String version = entityRepository.bumpCatalogVersion();
            return new CreatedAliasResult(alias, version);
        });
        if (created == null) {
            throw new IllegalStateException("별칭 생성 결과가 비어 있습니다.");
        }

        aiRefreshClient.notifyRefresh(created.catalogVersion());
        return CreateAliasResponse.of(created.alias(), created.catalogVersion());
    }

    public void deactivateAlias(String aliasId) {
        if (aliasId == null || aliasId.isBlank()) {
            throw StandardEntityException.badRequest("INVALID_ALIAS_ID", "aliasId가 필요합니다.");
        }

        String bumpedVersion = tx.execute(status -> {
            AliasItem existing = aliasRepository.findById(aliasId)
                    .orElseThrow(() -> StandardEntityException.notFound(
                            "ALIAS_NOT_FOUND",
                            "존재하지 않는 별칭입니다: " + aliasId
                    ));
            if (!existing.isActive()) {
                return null;
            }
            boolean deactivated = aliasRepository.deactivate(aliasId);
            return deactivated ? entityRepository.bumpCatalogVersion() : null;
        });

        if (bumpedVersion != null) {
            aiRefreshClient.notifyRefresh(bumpedVersion);
        }
    }

    private record CreatedAliasResult(AliasItem alias, String catalogVersion) {
    }
}
