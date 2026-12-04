package com.jevra.server.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.jevra.server.TestcontainersConfiguration;
import com.jevra.server.graph.CareerGraph.SkillLink;
import com.jevra.server.graph.CareerGraph.SkillsetLevel;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** HR 확정 경력에서 성장 점검에 쓰는 스킬셋 숙련도·직무 경력·직무등급과 보유기술 숙련도를 읽는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class ConfirmedCareerGraphBuilderTests {

    @Autowired
    ConfirmedCareerGraphBuilder builder;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void readsSkillsetLevelsAndSkillProficiency() {
        String employeeId = "E_CG_" + suffix(6);
        jdbc.update("INSERT INTO employee (id, display_name) VALUES (?, ?)", employeeId, "성장점검");
        String jobId = "J9" + suffix(4);
        jdbc.update("INSERT INTO job (id, name, job_definition) VALUES (?, ?, ?)", jobId, "개발", "정의");
        jdbc.update("INSERT INTO job_grade (id, name, sort_order) VALUES ('G3', 'G3', 3) ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO job_grade (id, name, sort_order) VALUES ('G2', 'G2', 2) ON CONFLICT (id) DO NOTHING");
        String skillsetId = "SS9" + suffix(4);
        jdbc.update("INSERT INTO skillset (id, job_id, name, skillset_scope) VALUES (?, ?, ?, ?)",
                skillsetId, jobId, "백엔드", "범위");
        // 같은 스킬셋이 두 행이면 숙련도가 높은 행을 쓴다.
        jobSkillset(employeeId, "G2", skillsetId, 2, 120, true);
        jobSkillset(employeeId, "G3", skillsetId, 4, 36, true);
        jobSkillset(employeeId, "G3", skillsetId, 5, 200, false);

        String categoryId = "TC9" + suffix(4);
        jdbc.update("INSERT INTO tech_category (id, category) VALUES (?, ?)", categoryId, "언어");
        String memberSkillId = "MS9" + suffix(4);
        jdbc.update("INSERT INTO member_skill_catalog (id, skill_name, tech_category_id) VALUES (?, ?, ?)",
                memberSkillId, "Java", categoryId);
        jdbc.update("INSERT INTO employee_skill (employee_id, member_skill_id, proficiency, is_active) "
                + "VALUES (?, ?, 'HIGH', TRUE)", employeeId, memberSkillId);

        var graph = builder.buildForEmployee(employeeId).orElseThrow();

        assertThat(graph.employee().skillsetLevels())
                .as("비활성 행은 빼고, 숙련도가 높은 행의 직무 경력·직무등급을 쓴다")
                .containsExactly(new SkillsetLevel(skillsetId, jobId, 4, 36, "G3"));
        assertThat(graph.skills()).extracting(SkillLink::proficiency).containsExactly(3);
    }

    private void jobSkillset(String employeeId, String gradeId, String skillsetId, int level, int months,
                             boolean active) {
        jdbc.update("""
                INSERT INTO employee_job_skillset (id, employee_id, job_grade_id, skillset_id, level, career_months, is_active)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, "ejs-" + suffix(12), employeeId, gradeId, skillsetId, level, months, active);
    }

    private static String suffix(int digits) {
        return String.format("%0" + digits + "d", Math.abs(UUID.randomUUID().hashCode()) % (long) Math.pow(10, digits));
    }
}
