package com.jevra.server.standard;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/**
 * 별칭 비교용 키({@code entity_alias.lookup_key}).
 *
 * <p>JevRA-AI {@code src/preprocess/preprocess.py}의 {@code make_key}와 같은 규칙이다:
 * HTML 엔티티 복원 → NFKC → 소문자 → 숫자·영문 소문자·한글과 이름의 일부인 {@code + # & .}만 남김 → 양 끝 {@code .} 제거.
 * 그래서 {@code C++}와 {@code C#}, {@code Vue.js}가 서로 다른 키가 된다.
 */
public final class LookupKeys {

    private static final Pattern NOT_KEY_CHAR = Pattern.compile("[^0-9a-z가-힣+#&.]");
    private static final Pattern EDGE_DOTS = Pattern.compile("^\\.+|\\.+$");

    private LookupKeys() {
    }

    public static String makeKey(String value) {
        String text = HtmlUtils.htmlUnescape(value == null ? "" : value);
        text = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String key = NOT_KEY_CHAR.matcher(text).replaceAll("");
        return EDGE_DOTS.matcher(key).replaceAll("");
    }
}
