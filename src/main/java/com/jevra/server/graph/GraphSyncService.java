package com.jevra.server.graph;

import com.jevra.server.config.TransactionConfig;
import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import com.jevra.server.graph.GraphSyncRepository.Command;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 확정된 경력을 Neo4j에 반영한다.
 *
 * <p>직원 한 명은 한 트랜잭션으로 처리한다. 옛 관계를 지우고 다시 넣으므로,
 * 여러 번 실행해도 중복되지 않고 빠진 항목이 남지 않는다.
 */
@Service
public class GraphSyncService {

    private static final Logger log = LoggerFactory.getLogger(GraphSyncService.class);

    private final GraphSyncRepository repository;
    private final TransactionTemplate tx;
    private boolean constraintsReady;

    public GraphSyncService(GraphSyncRepository repository,
                            @Qualifier(TransactionConfig.NEO4J) PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * 직원 한 명을 반영하고 그 직원의 함께 일함을 다시 계산한다.
     *
     * @param loadDate 진행 중인 참여의 종료일로 볼 적재일
     */
    public void sync(CareerGraph graph, LocalDate loadDate) {
        ensureConstraints();
        tx.executeWithoutResult(status -> {
            write(graph);
            rebuildWorkedWith(graph.employee().employeeId(), loadDate);
        });
    }

    /**
     * 여러 직원을 한 명씩 반영하고, 함께 일함은 마지막에 전체를 한 번 계산한다.
     * 실패한 직원은 되돌리고 나머지를 계속 반영한다.
     */
    public Result syncAll(Collection<CareerGraph> graphs, LocalDate loadDate) {
        ensureConstraints();
        var failures = new LinkedHashMap<String, String>();
        int synced = 0;
        for (CareerGraph graph : graphs) {
            String employeeId = graph.employee().employeeId();
            try {
                tx.executeWithoutResult(status -> write(graph));
                synced++;
            } catch (RuntimeException e) {
                log.error("그래프 반영 실패: {}", employeeId, e);
                failures.put(employeeId, String.valueOf(e.getMessage()));
            }
        }
        tx.executeWithoutResult(status -> rebuildWorkedWith(null, loadDate));
        return new Result(synced, failures);
    }

    /** @param failures 실패한 직원 ID와 원인 */
    public record Result(int synced, Map<String, String> failures) {
        public Result {
            failures = Map.copyOf(failures);
        }
    }

    private void write(CareerGraph graph) {
        var employee = graph.employee();
        var employeeParameters = new HashMap<String, Object>();
        employeeParameters.put("employeeId", employee.employeeId());
        employeeParameters.put("name", employee.name());
        employeeParameters.put("careerYears", employee.careerYears());
        employeeParameters.put("jobIds", employee.jobIds());
        employeeParameters.put("jobGradeIds", employee.jobGradeIds());
        employeeParameters.put("skillsetIds", employee.skillsetIds());
        employeeParameters.put("certificationIds", employee.certificationIds());
        employeeParameters.put("teamIds", employee.teamIds());
        employeeParameters.put("skillsetLevels", employee.skillsetLevels().stream()
                .map(GraphSyncService::skillsetLevelRow).toList());
        repository.execute(Command.UPSERT_EMPLOYEE, employeeParameters);
        repository.execute(Command.CLEAR_EMPLOYEE, Map.of("employeeId", employee.employeeId()));

        repository.execute(Command.UPSERT_PARTICIPATIONS, Map.of(
                "employeeId", employee.employeeId(),
                "rows", graph.participations().stream().map(GraphSyncService::participationRow).toList()));
        repository.execute(Command.UPSERT_SKILLS, Map.of(
                "employeeId", employee.employeeId(),
                "rows", graph.skills().stream().map(GraphSyncService::skillRow).toList()));
        repository.execute(Command.UPSERT_CLIENTS, Map.of("rows", clientRows(graph.participations())));
    }

    private void rebuildWorkedWith(String employeeId, LocalDate loadDate) {
        var parameters = new HashMap<String, Object>();
        parameters.put("employeeId", employeeId);
        repository.execute(Command.CLEAR_WORKED_WITH, parameters);
        parameters.put("loadDate", loadDate.toString());
        repository.execute(Command.REBUILD_WORKED_WITH, parameters);
    }

    private synchronized void ensureConstraints() {
        if (!constraintsReady) {
            repository.createConstraints();
            constraintsReady = true;
        }
    }

    private static Map<String, Object> participationRow(Participation participation) {
        Project project = participation.project();
        var row = new HashMap<String, Object>();
        row.put("projectId", project.projectId());
        row.put("projectName", project.name());
        row.put("businessType", project.businessType());
        row.put("projectYear", project.projectYear());
        row.put("internal", project.internal());
        row.put("domainIds", project.domainIds());
        row.put("sourceRowId", participation.sourceRowId());
        row.put("roleIds", participation.roleIds());
        row.put("skillIds", participation.skillIds());
        row.put("startDate", text(participation.startDate()));
        row.put("endDate", text(participation.endDate()));
        row.put("ongoing", participation.ongoing());
        row.put("durationMonths", participation.durationMonths());
        row.put("source", participation.source().name());
        row.put("confidence", participation.confidence());
        return row;
    }

    private static Map<String, Object> skillRow(SkillLink link) {
        var row = new HashMap<String, Object>();
        row.put("skillId", link.skill().skillId());
        row.put("name", link.skill().name());
        row.put("kind", link.skill().kind());
        row.put("origin", link.origin().name());
        row.put("sourceRowIds", link.sourceRowIds());
        row.put("source", link.source().name());
        row.put("confidence", link.confidence());
        row.put("proficiency", link.proficiency());
        return row;
    }

    private static Map<String, Object> skillsetLevelRow(SkillsetLevel level) {
        var row = new HashMap<String, Object>();
        row.put("skillsetId", level.skillsetId());
        row.put("jobId", level.jobId());
        row.put("level", level.level());
        row.put("careerMonths", level.careerMonths());
        row.put("jobGradeId", level.jobGradeId());
        return row;
    }

    private static List<Map<String, Object>> clientRows(List<Participation> participations) {
        var projects = new LinkedHashMap<String, Project>();
        participations.forEach(p -> projects.put(p.project().projectId(), p.project()));
        return projects.values().stream()
                .map(project -> Map.<String, Object>of(
                        "projectId", project.projectId(),
                        "clients", project.clients().stream().map(GraphSyncService::clientRow).toList()))
                .toList();
    }

    private static Map<String, Object> clientRow(Client client) {
        var row = new HashMap<String, Object>();
        row.put("clientId", client.clientId());
        row.put("name", client.name());
        row.put("groupName", client.groupName());
        return row;
    }

    private static String text(LocalDate date) {
        return date == null ? null : date.toString();
    }
}
