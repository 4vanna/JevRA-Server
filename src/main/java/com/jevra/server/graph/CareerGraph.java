package com.jevra.server.graph;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 직원 한 명을 Neo4j에 적재하기 위한 공통 모양.
 *
 * <p>입력(정규화 결과 파일, HR 확정 경력 등)이 무엇이든 이 모양으로 바꾸면 적재 코드는 하나로 처리한다.
 * 확정된 표준 ID만 담는다. HR 검토 대기와 EXCLUDED는 변환할 때 제외한다.
 */
public record CareerGraph(
        Employee employee,
        List<Participation> participations,
        List<SkillLink> skills
) {

    public CareerGraph {
        Objects.requireNonNull(employee, "employee");
        participations = List.copyOf(participations);
        skills = List.copyOf(skills);
        requireUnique(participations, p -> List.of(p.project().projectId(), p.sourceRowId()), "참여(프로젝트·원문 행)");
        requireUnique(skills, s -> s.skill().skillId(), "보유기술");
    }

    /**
     * 직원 노드. {@code careerYears}를 모르면 {@code null}.
     *
     * <p>직무·직무등급·스킬셋은 노드를 만들지 않고 직원 노드의 속성으로 둔다. 검색 조건으로만 쓰고
     * 그래프 화면에는 보이지 않는다. 한 직원이 여러 개를 가질 수 있어 중복을 없애고 정렬한다.
     *
     * @param skillsetLevels   스킬셋별 숙련도·직무 경력·직무등급 (성장 점검 비교). 스킬셋마다 하나다.
     * @param certificationIds 확정된 자격증 표준 ID
     * @param teamIds          현재 소속 팀 ID
     */
    public record Employee(
            String employeeId,
            String name,
            Double careerYears,
            List<String> jobIds,
            List<String> jobGradeIds,
            List<String> skillsetIds,
            List<SkillsetLevel> skillsetLevels,
            List<String> certificationIds,
            List<String> teamIds
    ) {
        public Employee {
            requireText(employeeId, "employeeId");
            requireText(name, "name");
            jobIds = sortedIds(jobIds, "jobIds");
            jobGradeIds = sortedIds(jobGradeIds, "jobGradeIds");
            skillsetIds = sortedIds(skillsetIds, "skillsetIds");
            skillsetLevels = skillsetLevels == null ? List.of() : skillsetLevels.stream()
                    .sorted(java.util.Comparator.comparing(SkillsetLevel::skillsetId)).toList();
            requireUnique(skillsetLevels, SkillsetLevel::skillsetId, "스킬셋 숙련도");
            certificationIds = sortedIds(certificationIds, "certificationIds");
            teamIds = sortedIds(teamIds, "teamIds");
        }

        /** 자격증·팀이 없는 직원. */
        public Employee(String employeeId, String name, Double careerYears, List<String> jobIds,
                        List<String> jobGradeIds, List<String> skillsetIds, List<SkillsetLevel> skillsetLevels) {
            this(employeeId, name, careerYears, jobIds, jobGradeIds, skillsetIds, skillsetLevels, List.of(),
                    List.of());
        }

        /** 스킬셋 숙련도가 없는 직원. */
        public Employee(String employeeId, String name, Double careerYears, List<String> jobIds,
                        List<String> jobGradeIds, List<String> skillsetIds) {
            this(employeeId, name, careerYears, jobIds, jobGradeIds, skillsetIds, List.of());
        }

        /** 직무 정보가 없는 직원. */
        public Employee(String employeeId, String name, Double careerYears) {
            this(employeeId, name, careerYears, List.of(), List.of(), List.of());
        }
    }

    /**
     * 스킬셋 하나의 숙련도. 직무 표에 같은 스킬셋이 여러 번 나오면 {@link #stronger}로 하나만 남긴다.
     *
     * @param level        숙련도 1~5
     * @param careerMonths 그 직무 경력(개월). 모르면 {@code null}
     * @param jobGradeId   직무등급 ID. 모르면 {@code null}
     */
    public record SkillsetLevel(String skillsetId, String jobId, int level, Integer careerMonths,
                                String jobGradeId) {
        public SkillsetLevel {
            requireText(skillsetId, "skillsetId");
            if (level < 1 || level > 5) {
                throw new IllegalArgumentException("스킬셋 숙련도는 1~5여야 합니다: " + skillsetId + " " + level);
            }
            if (careerMonths != null && careerMonths < 0) {
                throw new IllegalArgumentException("직무 경력은 0 이상이어야 합니다: " + skillsetId);
            }
        }

        /** 숙련도가 높은 쪽, 같으면 직무 경력이 긴 쪽. */
        public static SkillsetLevel stronger(SkillsetLevel first, SkillsetLevel second) {
            if (first.level() != second.level()) {
                return first.level() > second.level() ? first : second;
            }
            int firstMonths = first.careerMonths() == null ? -1 : first.careerMonths();
            int secondMonths = second.careerMonths() == null ? -1 : second.careerMonths();
            return secondMonths > firstMonths ? second : first;
        }
    }

    /**
     * 프로젝트 노드와 고객사. {@code clients}는 표준 목록의 최종 고객이며, 사내 프로젝트는 비운다.
     */
    public record Project(
            String projectId,
            String name,
            String businessType,
            Integer projectYear,
            boolean internal,
            List<String> domainIds,
            List<Client> clients
    ) {
        public Project {
            requireText(projectId, "projectId");
            requireText(name, "name");
            domainIds = List.copyOf(domainIds);
            clients = List.copyOf(clients);
            if (internal && !clients.isEmpty()) {
                throw new IllegalArgumentException("사내 프로젝트에는 고객사를 연결하지 않습니다: " + projectId);
            }
        }
    }

    /** 고객사 노드. */
    public record Client(String clientId, String name, String groupName) {
        public Client {
            requireText(clientId, "clientId");
            requireText(name, "name");
        }
    }

    /** 기술 노드. {@code skillId}는 프로젝트 기술이면 {@code S###}, 보유기술 표의 기술이면 {@code MS###}. */
    public record Skill(String skillId, String name, String kind) {
        public Skill {
            requireText(skillId, "skillId");
            requireText(name, "name");
        }
    }

    /**
     * 참여 관계. 같은 프로젝트라도 원문 행({@code sourceRowId})이 다르면 별개의 참여다.
     *
     * @param durationMonths 날짜 없이 기간만 적힌 경우의 개월 수 (예: 1년 8개월 → 20)
     */
    public record Participation(
            Project project,
            String sourceRowId,
            List<String> roleIds,
            List<String> skillIds,
            LocalDate startDate,
            LocalDate endDate,
            boolean ongoing,
            Integer durationMonths,
            FactSource source,
            Double confidence
    ) {
        public Participation {
            Objects.requireNonNull(project, "project");
            requireText(sourceRowId, "sourceRowId");
            Objects.requireNonNull(source, "source");
            requireConfidence(confidence);
            roleIds = List.copyOf(roleIds);
            skillIds = List.copyOf(skillIds);
            if (ongoing && endDate != null) {
                throw new IllegalArgumentException("진행 중인 참여에는 종료일이 없어야 합니다: " + sourceRowId);
            }
            if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
                throw new IllegalArgumentException("종료일이 시작일보다 빠릅니다: " + sourceRowId);
            }
        }

        /** 기간을 알 수 있는 참여만 함께 일함 계산에 쓴다. */
        public boolean hasPeriod() {
            return startDate != null && (endDate != null || ongoing);
        }
    }

    /**
     * 보유 관계. 같은 직원·기술은 하나이며 근거가 된 원문 행을 모두 모은다.
     *
     * @param proficiency 보유기술 표의 숙련도 1(하)~3(상). 프로젝트 기술이거나 모르면 {@code null}
     */
    public record SkillLink(
            Skill skill,
            SkillOrigin origin,
            List<String> sourceRowIds,
            FactSource source,
            Double confidence,
            Integer proficiency
    ) {
        public SkillLink {
            Objects.requireNonNull(skill, "skill");
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(source, "source");
            requireConfidence(confidence);
            sourceRowIds = List.copyOf(sourceRowIds);
            if (sourceRowIds.isEmpty()) {
                throw new IllegalArgumentException("보유기술에는 원문 행이 필요합니다: " + skill.skillId());
            }
            if (proficiency != null && (proficiency < 1 || proficiency > 3)) {
                throw new IllegalArgumentException("보유기술 숙련도는 1~3이어야 합니다: " + skill.skillId());
            }
        }

        /** 숙련도가 없는 보유 관계. */
        public SkillLink(Skill skill, SkillOrigin origin, List<String> sourceRowIds, FactSource source,
                         Double confidence) {
            this(skill, origin, sourceRowIds, source, confidence, null);
        }
    }

    /** 보유기술 표의 숙련도(상·중·하, HIGH·MEDIUM·LOW)를 1~3으로 바꾼다. 모르는 값은 {@code null}. */
    public static Integer proficiency(String value) {
        if (value == null) {
            return null;
        }
        return switch (value.strip().toUpperCase(java.util.Locale.ROOT)) {
            case "상", "HIGH" -> 3;
            case "중", "MEDIUM" -> 2;
            case "하", "LOW" -> 1;
            default -> null;
        };
    }

    /** 보유기술이 나온 곳. */
    public enum SkillOrigin {
        /** 프로젝트 수행이력에서 사용한 기술 */
        PROJECT,
        /** 보유기술 표에 적은 기술 */
        PROFILE
    }

    /** 관계의 출처 (Confluence 결정사항 9. 그래프 정의). */
    public enum FactSource {
        /** 원문 명시 */
        SOURCE_TEXT,
        /** Jev 판정 */
        JEV,
        /** HR 확정 */
        HR_CONFIRMED
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 값이 필요합니다.");
        }
    }

    /** {@code null}은 빈 목록으로 보고, 빈 ID는 거부한다. */
    private static List<String> sortedIds(List<String> ids, String field) {
        if (ids == null) {
            return List.of();
        }
        ids.forEach(id -> requireText(id, field));
        return ids.stream().distinct().sorted().toList();
    }

    private static void requireConfidence(Double confidence) {
        if (confidence != null && !(confidence >= 0.0 && confidence <= 1.0)) {
            throw new IllegalArgumentException("확신도는 0~1이어야 합니다: " + confidence);
        }
    }

    private static <T> void requireUnique(List<T> values, Function<T, Object> key, String label) {
        var seen = new HashSet<>();
        for (T value : values) {
            if (!seen.add(key.apply(value))) {
                throw new IllegalArgumentException(label + " 중복: " + key.apply(value));
            }
        }
    }
}
