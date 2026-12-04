package com.jevra.server.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.graph.CareerGraph.Client;
import com.jevra.server.graph.CareerGraph.Employee;
import com.jevra.server.graph.CareerGraph.FactSource;
import com.jevra.server.graph.CareerGraph.Participation;
import com.jevra.server.graph.CareerGraph.Project;
import com.jevra.server.graph.CareerGraph.Skill;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillOrigin;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CareerGraphTests {
    private static final Employee EMPLOYEE = new Employee("V001", "V001", 26.2);
    private static final LocalDate START = LocalDate.of(2026, 1, 7);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);

    @Test
    void keepsSameProjectOnDifferentRows() {
        var graph = graph(List.of(participation("V001:51", START, END, false),
                participation("V001:60", START, END, false)), List.of());

        assertThat(graph.participations()).hasSize(2);
    }

    @Test
    void rejectsSameProjectOnSameRow() {
        var row = participation("V001:51", START, END, false);

        assertThatThrownBy(() -> graph(List.of(row, row), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("V001:51");
    }

    @Test
    void keepsProjectAndProfileSkillsWithSameNameSeparately() {
        var graph = graph(List.of(), List.of(
                skill("S187", "PyTorch", SkillOrigin.PROJECT),
                skill("MS009", "PyTorch", SkillOrigin.PROFILE)));

        assertThat(graph.skills()).extracting(link -> link.skill().skillId()).containsExactly("S187", "MS009");
    }

    @Test
    void rejectsDuplicateSkillId() {
        var java = skill("S001", "Java", SkillOrigin.PROJECT);

        assertThatThrownBy(() -> graph(List.of(), List.of(java, java)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("S001");
    }

    @Test
    void tellsWhetherPeriodIsKnown() {
        assertThat(participation("r1", START, END, false).hasPeriod()).isTrue();
        assertThat(participation("r2", START, null, true).hasPeriod()).isTrue();
        assertThat(participation("r3", START, null, false).hasPeriod()).isFalse();
        assertThat(participation("r4", null, null, false).hasPeriod()).isFalse();
    }

    @Test
    void rejectsInvalidPeriod() {
        assertThatThrownBy(() -> participation("r1", END, START, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> participation("r2", START, END, true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsClientOnInternalProject() {
        var client = new Client("C02", "SK텔레콤", "SK그룹");

        assertThatThrownBy(() -> new Project("P0001", "사내", "구축", 2026, true, List.of(), List.of(client)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankIdAndOutOfRangeConfidence() {
        assertThatThrownBy(() -> new Employee(" ", "이름", null)).isInstanceOf(IllegalArgumentException.class);
        for (double confidence : new double[] {-0.1, 1.1, Double.NaN}) {
            assertThatThrownBy(() -> new SkillLink(new Skill("S001", "Java", null), SkillOrigin.PROJECT,
                    List.of("V001:51"), FactSource.JEV, confidence)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void keepsJobsUniqueAndSorted() {
        var employee = new Employee("V001", "V001", null,
                List.of("J05", "J02", "J05"), null, List.of("SS10", "SS03"));

        assertThat(employee.jobIds()).containsExactly("J02", "J05");
        assertThat(employee.jobGradeIds()).as("null은 빈 목록").isEmpty();
        assertThat(employee.skillsetIds()).containsExactly("SS03", "SS10");
        assertThat(EMPLOYEE.jobIds()).as("직무 없이 만든 직원").isEmpty();
        assertThatThrownBy(() -> new Employee("V001", "V001", null, List.of(" "), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("jobIds");
    }

    @Test
    void doesNotChangeWhenInputListChanges() {
        var skills = new ArrayList<>(List.of(skill("S001", "Java", SkillOrigin.PROJECT)));
        var graph = graph(List.of(), skills);

        skills.clear();

        assertThat(graph.skills()).hasSize(1);
    }

    private static CareerGraph graph(List<Participation> participations, List<SkillLink> skills) {
        return new CareerGraph(EMPLOYEE, participations, skills);
    }

    private static Participation participation(String rowId, LocalDate start, LocalDate end, boolean ongoing) {
        var project = new Project("P1058", "SK텔레콤 2026년 네트워크 장애 관제 유지관리", "운영", 2026, false,
                List.of("D01"), List.of(new Client("C02", "SK텔레콤", "SK그룹")));
        return new Participation(project, rowId, List.of("R14"), List.of("S352"), start, end, ongoing, null,
                FactSource.JEV, 0.95);
    }

    @Test
    void keepsTheStrongerSkillsetRow() {
        var low = new CareerGraph.SkillsetLevel("SS10", "J05", 2, 120, "G3");
        var high = new CareerGraph.SkillsetLevel("SS10", "J05", 4, 12, "G2");
        var longer = new CareerGraph.SkillsetLevel("SS10", "J05", 4, 36, null);

        assertThat(CareerGraph.SkillsetLevel.stronger(low, high)).as("숙련도가 높은 행").isEqualTo(high);
        assertThat(CareerGraph.SkillsetLevel.stronger(high, longer)).as("같으면 직무 경력이 긴 행").isEqualTo(longer);
        assertThatThrownBy(() -> new CareerGraph.SkillsetLevel("SS10", null, 6, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CareerGraph.proficiency("상")).isEqualTo(3);
        assertThat(CareerGraph.proficiency("LOW")).isEqualTo(1);
        assertThat(CareerGraph.proficiency("모름")).isNull();
    }

    private static SkillLink skill(String id, String name, SkillOrigin origin) {
        return new SkillLink(new Skill(id, name, null), origin, List.of("V001:51"), FactSource.JEV, 0.95);
    }
}
