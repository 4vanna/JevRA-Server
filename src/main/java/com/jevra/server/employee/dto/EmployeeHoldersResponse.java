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

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(
            String employeeId,
            BigDecimal careerYears,
            Integer level,
            Integer careerMonths
    ) {
    }
}
