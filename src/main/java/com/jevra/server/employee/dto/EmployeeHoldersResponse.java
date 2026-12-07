package com.jevra.server.employee.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.List;

/**
 * 보유기술 또는 스킬셋 보유자 목록 응답 DTO (#143, JEV-206).
 * 값이 없는 칸은 0으로 채우지 않고 JSON에서 생략한다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EmployeeHoldersResponse(
        String memberSkillId,
        String skillsetId,
        List<Item> items
) {

    public static EmployeeHoldersResponse forMemberSkill(String memberSkillId, List<Item> items) {
        return new EmployeeHoldersResponse(memberSkillId, null, items);
    }

    public static EmployeeHoldersResponse forSkillset(String skillsetId, List<Item> items) {
        return new EmployeeHoldersResponse(null, skillsetId, items);
    }

    /**
     * 보유자 한 명.
     *
     * <ul>
     *   <li>조회 범위 안 직원: {@code employeeId}, {@code name}, {@code level}, {@code careerYears},
     *       (스킬셋 조회 시) {@code careerMonths}, {@code jobGradeId} (null 값은 생략)</li>
     *   <li>조회 범위 밖 직원(익명): {@code years}(1년 단위 정수 반올림), {@code level}만 포함</li>
     * </ul>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(
            String employeeId,
            String name,
            BigDecimal careerYears,
            Integer level,
            Integer careerMonths,
            String jobGradeId,
            Integer years
    ) {
        public static Item anonymous(int years, int level) {
            return new Item(null, null, null, level, null, null, years);
        }
    }
}
