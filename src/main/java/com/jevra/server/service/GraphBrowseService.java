package com.jevra.server.service;

import com.jevra.server.dto.GraphData;
import com.jevra.server.dto.GraphNeighborsResponse;
import com.jevra.server.dto.GraphNodeDetailResponse;
import com.jevra.server.dto.GraphNodeType;
import com.jevra.server.dto.GraphOverviewResponse;
import com.jevra.server.dto.GraphRelationshipType;
import com.jevra.server.dto.GraphResponse;
import com.jevra.server.profile.ProfileAccessScope.Scope;
import com.jevra.server.profile.ProfileFileException;
import com.jevra.server.repository.GraphSearchRepository;
import com.jevra.server.repository.GraphSearchRepository.Query;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 그래프 탐색. 모든 조회는 로그인 사용자의 조회 범위({@link Scope}) 안의 직원만 보여준다.
 * 범위 밖 직원 노드를 직접 열면 403, 함께 딸려 나오는 노드라면 결과에서 뺀다.
 */
@Service
public class GraphBrowseService {
    private static final String EMPLOYEE_PREFIX = "EMPLOYEE:";

    private static final int MAX_OFFSET = 10_000;

    private final GraphSearchRepository repository;
    private final long overviewCacheTtlNanos;
    private final LongSupplier nanoClock;
    private final Map<OverviewCacheKey, CachedOverview> overviewCache = new ConcurrentHashMap<>();
    private final AtomicLong overviewCacheGeneration = new AtomicLong();

    public GraphBrowseService(GraphSearchRepository repository) {
        this(repository, Duration.ZERO, System::nanoTime);
    }

    @Autowired
    public GraphBrowseService(
            GraphSearchRepository repository,
            @Value("${jevra.graph.overview-cache-ttl:60s}") Duration overviewCacheTtl) {
        this(repository, overviewCacheTtl, System::nanoTime);
    }

    GraphBrowseService(GraphSearchRepository repository, Duration overviewCacheTtl, LongSupplier nanoClock) {
        this.repository = repository;
        this.overviewCacheTtlNanos = overviewCacheTtl == null || overviewCacheTtl.isNegative() || overviewCacheTtl.isZero()
                ? 0L
                : overviewCacheTtl.toNanos();
        this.nanoClock = nanoClock;
    }

    /** 경력 확정 그래프 동기화 완료 시 전사 개요 캐시를 비운다. */
    public void evictOverviewCache() {
        overviewCacheGeneration.incrementAndGet();
        overviewCache.clear();
    }

    public GraphResponse browse(Scope scope, String centerNodeId, int depth, int limitNodes, int limitEdges,
                                List<GraphNodeType> nodeTypes) {
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new LinkedHashSet<GraphData.Edge>();
        boolean hasCenter = centerNodeId != null && !centerNodeId.isBlank();
        if (hasCenter) {
            GraphData.Node center = findNode(centerNodeId);
            if (center == null) {
                return new GraphResponse(false, List.of(), List.of());
            }
            requireVisible(scope, center);
            nodes.put(center.id(), center);
        }

        boolean truncated = false;
        // 중심이 없으면 시작점이 없으므로 한 번만 읽는다.
        for (int step = 0; step < (hasCenter ? depth : 1); step++) {
            int before = nodes.size();
            List<Map<String, Object>> rows = repository.execute(Query.GRAPH_BROWSE, scoped(scope, Map.of(
                    "nodeIds", List.copyOf(nodes.keySet()),
                    "nodeTypes", nodeTypes.stream().map(Enum::name).distinct().toList(),
                    // 한도를 넘는 것이 있는지 알 수 있게 하나 더 읽는다.
                    "rowLimit", limitEdges + 1)));
            for (var row : rows) {
                truncated |= !add(row, nodes, edges, limitNodes, limitEdges);
            }
            // 관계가 한도만큼 찼어도 남은 것이 있는지 모르면 한 번 더 읽어 truncated를 정한다.
            if (nodes.size() == before || (truncated && edges.size() >= limitEdges)) {
                break;
            }
        }
        return new GraphResponse(truncated, List.copyOf(nodes.values()), List.copyOf(edges));
    }

    /** @return 한도 때문에 넣지 못했으면 false */
    private static boolean add(Map<String, Object> row, Map<String, GraphData.Node> nodes,
                               LinkedHashSet<GraphData.Edge> edges, int limitNodes, int limitEdges) {
        GraphData.Node source = GraphData.Node.from(row.get("source"));
        GraphData.Node target = GraphData.Node.from(row.get("target"));
        if (source == null || target == null || !(row.get("relationshipType") instanceof String type)) {
            return true;
        }
        var edge = GraphData.Edge.of(source.id(), target.id(), type, true);
        if (edges.contains(edge)) {
            return true;
        }
        long added = Stream.of(source.id(), target.id()).distinct().filter(id -> !nodes.containsKey(id)).count();
        if (nodes.size() + added > limitNodes || edges.size() >= limitEdges) {
            return false;
        }
        nodes.putIfAbsent(source.id(), source);
        nodes.putIfAbsent(target.id(), target);
        edges.add(edge);
        return true;
    }

    public GraphOverviewResponse overview(Scope scope, List<GraphNodeType> nodeTypes, boolean includeIsolated) {
        List<String> distinctTypes = nodeTypes.stream().map(Enum::name).distinct().sorted().toList();
        List<String> types = distinctTypes.size() == GraphNodeType.values().length ? List.of() : distinctTypes;
        boolean cacheable = scope.unrestricted() && overviewCacheTtlNanos > 0;
        OverviewCacheKey cacheKey = cacheable ? new OverviewCacheKey(types, includeIsolated) : null;
        long generation = cacheable ? overviewCacheGeneration.get() : 0L;
        if (cacheable) {
            long now = nanoClock.getAsLong();
            CachedOverview cached = overviewCache.get(cacheKey);
            if (cached != null) {
                if (now - cached.expiresAtNanos() < 0) {
                    return cached.response();
                }
                overviewCache.remove(cacheKey, cached);
            }
        }
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_OVERVIEW, scoped(scope, Map.of(
                "nodeTypes", types,
                "includeIsolated", includeIsolated)));
        var counts = new LinkedHashMap<String, Integer>();
        for (GraphNodeType type : GraphNodeType.values()) {
            if (types.isEmpty() || types.contains(type.name())) {
                counts.put(type.name(), 0);
            }
        }
        var nodes = new ArrayList<GraphOverviewResponse.Node>(rows.size());
        for (var row : rows) {
            if (row.get("id") instanceof String id && row.get("type") instanceof String type) {
                int degree = row.get("degree") instanceof Number number ? number.intValue() : 0;
                String label = row.get("label") instanceof String text ? text : id;
                nodes.add("EMPLOYEE".equals(type)
                        ? employeeOverviewNode(id, label, degree, row)
                        : new GraphOverviewResponse.Node(id, type, label, degree));
                counts.merge(type, 1, Integer::sum);
            }
        }
        GraphOverviewResponse response = new GraphOverviewResponse(
                List.copyOf(nodes), Collections.unmodifiableMap(counts));
        if (cacheable && overviewCacheGeneration.get() == generation) {
            long now = nanoClock.getAsLong();
            overviewCache.entrySet().removeIf(entry -> now - entry.getValue().expiresAtNanos() >= 0);
            CachedOverview entry = new CachedOverview(response, now + overviewCacheTtlNanos);
            overviewCache.put(cacheKey, entry);
            if (overviewCacheGeneration.get() != generation) {
                overviewCache.remove(cacheKey, entry);
            }
        }
        return response;
    }

    private record OverviewCacheKey(List<String> nodeTypes, boolean includeIsolated) {}

    private record CachedOverview(GraphOverviewResponse response, long expiresAtNanos) {}

    /**
     * 직원 노드의 산점도 지표(m, 스킬셋, 보유기술, 참여 목록)를 조립한다.
     * 주력 스킬셋은 직무 경력이 가장 긴 것(같으면 숙련도가 높은 것)으로 고른다 (성장 점검과 같은 기준).
     */
    private static GraphOverviewResponse.Node employeeOverviewNode(
            String id, String label, int degree, Map<String, Object> row) {
        List<String> rawSsIds = texts(row.get("ssIds"));
        List<Integer> rawSsLevels = integers(row.get("ssLevels"));
        List<Integer> rawSsMonths = integers(row.get("ssCareerMonths"));
        int ssCount = Math.min(rawSsIds.size(), rawSsLevels.size());
        var ssIds = new ArrayList<String>(ssCount);
        var ssLevels = new ArrayList<Integer>(ssCount);
        var ssYears = new ArrayList<Double>(ssCount);
        int primaryIndex = -1;
        int bestMonths = Integer.MIN_VALUE;
        int bestLevel = Integer.MIN_VALUE;
        for (int i = 0; i < ssCount; i++) {
            int level = rawSsLevels.get(i);
            int months = i < rawSsMonths.size() ? rawSsMonths.get(i) : -1;
            ssIds.add(rawSsIds.get(i));
            ssLevels.add(level);
            ssYears.add(months >= 0 ? oneDecimal(months / 12.0) : null);
            if (months > bestMonths || (months == bestMonths && level > bestLevel)) {
                bestMonths = months;
                bestLevel = level;
                primaryIndex = i;
            }
        }

        var pfIds = new ArrayList<String>();
        var pfLevels = new ArrayList<Integer>();
        int pfSum = 0;
        if (row.get("profileSkills") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> skill
                        && skill.get("id") instanceof String skillId
                        && skill.get("level") instanceof Number proficiency) {
                    int level = proficiency.intValue();
                    pfIds.add(skillId);
                    pfLevels.add(level);
                    pfSum += level;
                }
            }
        }

        var parts = new ArrayList<GraphOverviewResponse.Participation>();
        if (row.get("parts") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> part && part.get("p") instanceof String projectId) {
                    parts.add(new GraphOverviewResponse.Participation(
                            projectId,
                            texts(part.get("skillIds")),
                            part.get("start") instanceof String start ? start : null,
                            part.get("end") instanceof String end ? end : null));
                }
            }
        }

        Integer primaryLevel = primaryIndex >= 0 ? ssLevels.get(primaryIndex) : null;
        Double primaryYears = primaryIndex >= 0 ? ssYears.get(primaryIndex) : null;
        Double skillAvg = pfLevels.isEmpty() ? null : twoDecimals((double) pfSum / pfLevels.size());
        Double career = row.get("careerYears") instanceof Number value ? value.doubleValue() : null;
        var metrics = new GraphOverviewResponse.Metrics(primaryLevel, primaryYears, skillAvg, career);

        return new GraphOverviewResponse.Node(
                id,
                "EMPLOYEE",
                label,
                degree,
                metrics,
                List.copyOf(ssIds),
                List.copyOf(ssLevels),
                // 모르는 직무 경력(-1)은 null로 남겨야 인덱스가 유지된다.
                Collections.unmodifiableList(ssYears),
                List.copyOf(pfIds),
                List.copyOf(pfLevels),
                List.copyOf(parts));
    }

    private static List<String> texts(Object value) {
        return value instanceof List<?> list
                ? list.stream().filter(String.class::isInstance).map(String.class::cast).toList()
                : List.of();
    }

    private static List<Integer> integers(Object value) {
        return value instanceof List<?> list
                ? list.stream().filter(Number.class::isInstance).map(n -> ((Number) n).intValue()).toList()
                : List.of();
    }

    private static double oneDecimal(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private static double twoDecimals(double value) {
        return Math.round(value * 100) / 100.0;
    }

    public GraphNodeDetailResponse detail(Scope scope, String nodeId) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE_DETAIL,
                scoped(scope, Map.of("nodeId", nodeId.strip())));
        Map<String, Object> row = rows.isEmpty() ? null : rows.get(0);
        GraphData.Node node = row == null ? null : GraphData.Node.from(row.get("node"));
        if (node == null) {
            throw notFound();
        }
        requireVisible(scope, node);
        var counts = new LinkedHashMap<String, Integer>();
        for (GraphNodeType type : GraphNodeType.values()) {
            counts.put(type.name(), 0);
        }
        if (row.get("neighborCounts") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> count && count.get("type") instanceof String type
                        && count.get("count") instanceof Number number) {
                    counts.put(type, number.intValue());
                }
            }
        }
        return new GraphNodeDetailResponse(node.id(), node.type(), node.label(), counts, node.properties());
    }

    public GraphNeighborsResponse neighbors(Scope scope, String nodeId, String cursor, int limit,
                                            List<GraphRelationshipType> types) {
        int offset = offset(cursor);
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE_NEIGHBORS, scoped(scope, Map.of(
                "nodeId", nodeId.strip(),
                "types", types.stream().map(Enum::name).distinct().toList(),
                "offset", offset,
                "limit", limit)));
        GraphData.Node root = rows.isEmpty() ? null : GraphData.Node.from(rows.get(0).get("node"));
        if (root == null) {
            throw notFound();
        }
        requireVisible(scope, root);
        Map<String, Object> row = rows.get(0);
        var nodes = new LinkedHashMap<String, GraphData.Node>();
        var edges = new ArrayList<GraphData.Edge>();
        if (row.get("connections") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof Map<?, ?> connection
                        && connection.get("relationshipType") instanceof String type) {
                    GraphData.Node neighbor = GraphData.Node.from(connection.get("node"));
                    if (neighbor != null) {
                        nodes.putIfAbsent(neighbor.id(), neighbor);
                        edges.add(GraphData.Edge.of(root.id(), neighbor.id(), type,
                                Boolean.TRUE.equals(connection.get("outgoing"))));
                    }
                }
            }
        }
        int total = row.get("total") instanceof Number value ? value.intValue() : 0;
        int next = offset + limit;
        return new GraphNeighborsResponse(List.copyOf(nodes.values()), List.copyOf(edges),
                next < total ? String.valueOf(next) : null);
    }

    private GraphData.Node findNode(String nodeId) {
        List<Map<String, Object>> rows = repository.execute(Query.GRAPH_NODE, Map.of("nodeId", nodeId.strip()));
        return rows.isEmpty() ? null : GraphData.Node.from(rows.get(0).get("node"));
    }

    /** 조회 조건에 조회 범위를 붙인다. {@code employeeIds}가 null이면 전체 직원이라 Map.of를 쓸 수 없다. */
    private static Map<String, Object> scoped(Scope scope, Map<String, Object> parameters) {
        var scoped = new HashMap<String, Object>(parameters);
        scoped.put("employeeIds", scope.cypherEmployeeIds());
        return scoped;
    }

    /** 범위 밖 직원 노드를 직접 열면 403. 직원이 아닌 노드는 누구나 본다. */
    private static void requireVisible(Scope scope, GraphData.Node node) {
        if ("EMPLOYEE".equals(node.type()) && node.id().startsWith(EMPLOYEE_PREFIX)
                && !scope.allows(node.id().substring(EMPLOYEE_PREFIX.length()))) {
            throw ProfileFileException.forbidden("이 직원의 그래프를 볼 권한이 없습니다.");
        }
    }

    private static int offset(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            int offset = Integer.parseInt(cursor.strip());
            if (offset >= 0 && offset <= MAX_OFFSET) {
                return offset;
            }
        } catch (NumberFormatException e) {
            // 아래에서 같은 오류로 알린다.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursor is invalid");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Graph node not found");
    }
}
