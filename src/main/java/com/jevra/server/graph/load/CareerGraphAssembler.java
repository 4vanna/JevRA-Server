package com.jevra.server.graph.load;

import com.jevra.server.graph.CareerGraph;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 전처리 결과(기간)와 확정 판정(표준 ID), 표준 목록(이름)을 합쳐 {@link CareerGraph}로 만든다. */
public final class CareerGraphAssembler {

    private final StandardCatalog catalog;

    public CareerGraphAssembler(StandardCatalog catalog) {
        this.catalog = catalog;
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
        skills.addAll(skillLinks(ofField(decisions, "skills"), SkillOrigin.PROJECT));
        skills.addAll(skillLinks(ofField(decisions, "member_skill"), SkillOrigin.PROFILE));
        // 프로필에 이름이 없어 구성원 ID를 이름으로 쓴다.
        // 직무·직무등급·스킬셋은 직무 표 두 개(profile_job, member_job)의 행마다 판정되므로 파일 전체에서 모은다.
        var employee = new Employee(profile.memberId(), profile.memberId(), profile.careerYears(),
                ids(decisions, "job"), ids(decisions, "job_grade"), ids(decisions, "skillset"));
        return new CareerGraph(employee, participations, skills);
    }

    private List<SkillLink> skillLinks(List<Decision> decisions, SkillOrigin origin) {
        Map<String, List<String>> rows = decisions.stream().collect(Collectors.groupingBy(Decision::standardId,
                Collectors.mapping(Decision::rowId, Collectors.toList())));
        return strongest(decisions).values().stream()
                .map(decision -> new SkillLink(catalog.skill(decision.standardId()), origin,
                        rows.get(decision.standardId()).stream().distinct().sorted().toList(),
                        decision.source(), decision.confidence()))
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
