package com.jevra.server.graph.load;

import com.jevra.server.graph.CareerGraph.FactSource;

/**
 * 확정된 정규화 판정 하나. HR 검토 대기와 EXCLUDED는 담지 않는다.
 *
 * @param field 원문 칸 (project, role, skills, member_skill 등)
 */
public record Decision(String fileId, String rowId, String field, String standardId,
                       FactSource source, Double confidence) {
}
