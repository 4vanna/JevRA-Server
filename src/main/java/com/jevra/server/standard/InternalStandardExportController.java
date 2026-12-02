package com.jevra.server.standard;

import com.jevra.server.standard.dto.StandardsExportResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 서버 내부 표준·별칭 전체 내보내기 API (API-049).
 *
 * <p>JWT 리소스 서버 필터를 거치지 않고 정적 공유 토큰({@code BE_STANDARDS_TOKEN})으로 인증한다.
 */
@RestController
@RequestMapping("/internal/api/v1/standards")
public class InternalStandardExportController {

    private final StandardExportService exportService;

    public InternalStandardExportController(StandardExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/export")
    public StandardsExportResponse export(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization
    ) {
        exportService.verifyBearerToken(authorization);
        return exportService.exportAll();
    }
}
