package com.jevra.server.auth;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * 브라우저에서 열린 주소를 JevRA 앱({@code jevra://})으로 넘기는 중계 페이지 (#179).
 * Slack 은 콜백 주소로 HTTPS 만 받고, 앱은 웹 화면이 없어서 서버가 대신 받아 앱을 띄운다.
 */
@Hidden
@RestController
public class AppLinkController {

    /** 다른 스킴·{@code ..}·퍼센트 인코딩이 섞이지 않도록 화면 경로 문자를 제한한다. */
    private static final Pattern SCREEN_PATH = Pattern.compile("^/[A-Za-z0-9/_-]*$");

    private static final String SCRIPT = "location.replace(document.getElementById('open').getAttribute('href'));";
    private static final String STYLE = "body{font-family:system-ui,sans-serif;max-width:28rem;margin:4rem auto;padding:0 1rem;"
            + "line-height:1.6;color:#222}a{display:inline-block;padding:.6rem 1.2rem;border-radius:.4rem;"
            + "background:#4a154b;color:#fff;text-decoration:none}";
    // 인라인 스크립트·스타일은 고정 문자열이라 해시로만 허용한다.
    private static final String CSP = "default-src 'none'; script-src '" + sha256(SCRIPT) + "'; style-src '" + sha256(STYLE)
            + "'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    @GetMapping("/auth/slack/callback")
    public ResponseEntity<String> slackCallback(HttpServletRequest request) {
        // 쿼리는 해석하지 않고 그대로 넘긴다. code·state 검증은 앱과 POST /api/v1/auth/slack 이 한다.
        String query = request.getQueryString();
        return page("jevra://auth/slack/callback?" + (query == null ? "" : query));
    }

    @GetMapping("/open/**")
    public ResponseEntity<String> open(HttpServletRequest request) {
        String path = request.getRequestURI().substring((request.getContextPath() + "/open").length());
        if (!SCREEN_PATH.matcher(path).matches()) {
            return ResponseEntity.badRequest().build();
        }
        return page("jevra://open" + path);
    }

    private static ResponseEntity<String> page(String appUrl) {
        String html = """
                <!doctype html>
                <html lang="ko">
                <head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">\
                <title>JevRA 열기</title><style>%s</style></head>
                <body>
                <p>JevRA 앱을 여는 중입니다…</p>
                <p><a id="open" href="%s">JevRA 열기</a></p>
                <p>앱이 열리지 않으면 위 버튼을 누르세요. 앱이 설치되어 있지 않다면 담당자에게 설치를 요청하세요.</p>
                <script>%s</script>
                </body>
                </html>
                """.formatted(STYLE, HtmlUtils.htmlEscape(appUrl), SCRIPT);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                // 주소에 Slack 인가 code 가 있으므로 다른 곳으로 흘리지 않는다.
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", CSP)
                .header("X-Content-Type-Options", "nosniff")
                .body(html);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return "sha256-" + Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
