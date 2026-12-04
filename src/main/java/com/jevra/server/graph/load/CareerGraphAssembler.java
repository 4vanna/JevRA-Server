package com.jevra.server.graph.load;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 전처리 결과(기간)와 확정 판정(표준 ID), 표준 목록(이름)을 합쳐 {@link CareerGraph}로 만든다. */
public final class CareerGraphAssembler {

    private final StandardCatalog catalog;
    private final Map<String, String> names;

    public CareerGraphAssembler(StandardCatalog catalog) {
        this(catalog, Map.of());
    }

    /** @param names 구성원 ID → 이름. 없는 구성원은 구성원 ID를 이름으로 쓴다. */
    public CareerGraphAssembler(StandardCatalog catalog, Map<String, String> names) {
        this.catalog = catalog;
        this.names = Map.copyOf(names);
    }

    public List<CareerGraph> assemble(List<PreprocessedProfile> profiles, List<Decision> decisions) {
        Map<String, List<Decision>> byFile = decisions.stream().collect(Collectors.groupingBy(Decision::fileId));
        return profiles.stream()
                .map(profile -> assemble(profile, byFile.getOrDefault(profile.fileId(), List.of())))
                .toList();
    }

    private CareerGraph assemble(PreprocessedProfile profile, List<Decision> decisions) {
        Map<String, List<Decision>> byRow = decisions.stream().collect(Collectors.groupingBy(Decision::rowId));
        var participations = new ArrayList<Participation>();
        for (var row : profile.projectRows()) {
            List<Decision> inRow = byRow.getOrDefault(row.rowId(), List.of());
            // 프로젝트가 확정되지 않은 행은 참여를 만들지 않는다.
            for (Decision project : strongest(ofField(inRow, "project")).values()) {
                participations.add(new Participation(catalog.project(project.standardId()), row.rowId(),
                        ids(inRow, "role"), ids(inRow, "skills"), row.start(), row.end(), row.ongoing(),
                        row.durationMonths(), project.source(), project.confidence()));
            }
        }
        var skills = new ArrayList<SkillLink>();
        skills.addAll(skillLinks(ofField(decisions, "skills"), SkillOrigin.PROJECT, Map.of()));
        skills.addAll(skillLinks(ofField(decisions, "member_skill"), SkillOrigin.PROFILE,
                profile.memberSkillProficiency()));
        // 프로필에 이름이 없어 이름 목록에서 찾고, 목록에 없으면 구성원 ID를 이름으로 쓴다.
        // 직무·직무등급·스킬셋은 직무 표 두 개(profile_job, member_job)의 행마다 판정되므로 파일 전체에서 모은다.
        // 팀은 소속 이력 중 지금 팀(is_current) 행만 쓴다.
        List<Decision> currentTeams = ofField(decisions, "team").stream()
                .filter(decision -> profile.currentAssignmentRowIds().contains(decision.rowId())).toList();
        var employee = new Employee(profile.memberId(), names.getOrDefault(profile.memberId(), profile.memberId()),
                profile.careerYears(), ids(decisions, "job"), ids(decisions, "job_grade"),
                ids(decisions, "skillset"), skillsetLevels(profile, byRow), ids(decisions, "cert_name"),
                ids(currentTeams, "team"));
        return new CareerGraph(employee, participations, skills);
    }

    /**
     * 직무 표의 행마다 확정된 스킬셋에 그 행의 숙련도·직무 경력과 같은 행의 직무·직무등급을 붙인다.
     * 숙련도가 없는 행은 뺀다.
     */
    private static List<SkillsetLevel> skillsetLevels(PreprocessedProfile profile,
                                                      Map<String, List<Decision>> byRow) {
        var levels = new LinkedHashMap<String, SkillsetLevel>();
        profile.jobRows().forEach((rowId, row) -> {
            List<Decision> inRow = byRow.getOrDefault(rowId, List.of());
            Decision skillset = first(inRow, "skillset");
            if (skillset == null || row.level() == null || row.level() < 1 || row.level() > 5) {
                return;
            }
            Decision job = first(inRow, "job");
            Decision grade = first(inRow, "job_grade");
            var level = new SkillsetLevel(skillset.standardId(), job == null ? null : job.standardId(),
                    row.level(), row.careerMonths() == null || row.careerMonths() < 0 ? null : row.careerMonths(),
                    grade == null ? null : grade.standardId());
            levels.merge(level.skillsetId(), level, SkillsetLevel::stronger);
        });
        return List.copyOf(levels.values());
    }

    /** 한 행에서 그 칸의 판정 중 확신도가 가장 높은 것. */
    private static Decision first(List<Decision> decisions, String field) {
        return ofField(decisions, field).stream()
                .max(Comparator.comparingDouble(d -> d.confidence() == null ? 0.0 : d.confidence()))
                .orElse(null);
    }

    private List<SkillLink> skillLinks(List<Decision> decisions, SkillOrigin origin,
                                       Map<String, String> proficiencyByRow) {
        Map<String, List<String>> rows = decisions.stream().collect(Collectors.groupingBy(Decision::standardId,
                Collectors.mapping(Decision::rowId, Collectors.toList())));
        return strongest(decisions).values().stream()
                .map(decision -> {
                    List<String> rowIds = rows.get(decision.standardId()).stream().distinct().sorted().toList();
                    // 같은 기술이 여러 행에 있으면 높은 숙련도를 쓴다.
                    Integer proficiency = rowIds.stream()
                            .map(rowId -> CareerGraph.proficiency(proficiencyByRow.get(rowId)))
                            .filter(java.util.Objects::nonNull).max(Integer::compare).orElse(null);
                    return new SkillLink(catalog.skill(decision.standardId()), origin, rowIds,
                            decision.source(), decision.confidence(), proficiency);
                })
                .toList();
    }

    /** 같은 표준 ID가 여러 번 나오면 확신도가 가장 높은 판정을 남긴다. */
    private static Map<String, Decision> strongest(List<Decision> decisions) {
        var result = new LinkedHashMap<String, Decision>();
        Comparator<Decision> byConfidence =
                Comparator.comparingDouble(d -> d.confidence() == null ? 0.0 : d.confidence());
        decisions.forEach(decision -> result.merge(decision.standardId(), decision,
                (first, second) -> byConfidence.compare(second, first) > 0 ? second : first));
        return result;
    }

    private static List<Decision> ofField(List<Decision> decisions, String field) {
        return decisions.stream().filter(decision -> decision.field().equals(field)).toList();
    }

    private static List<String> ids(List<Decision> decisions, String field) {
        return ofField(decisions, field).stream().map(Decision::standardId).distinct().toList();
    }
}
