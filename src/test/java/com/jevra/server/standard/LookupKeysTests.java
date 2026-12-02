package com.jevra.server.standard;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 기대값은 JevRA-AI {@code src/preprocess/preprocess.py}의 {@code make_key}를 그대로 실행한 결과다. */
class LookupKeysTests {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "C++|c++",
            "C#|c#",
            "Vue.js|vue.js",
            ".NET|net",
            "SK C&C|skc&c",
            "ＪＡＶＡ 8|java8",
            "AT&amp;T|at&t",
            "인프라 SA|인프라sa",
            "'  Node.JS. '|node.js",
            "(-_-)|''",
            "Spring Boot 3.2|springboot3.2",
            "철도공|철도공",
    })
    void AI_make_key와_같은_키를_만든다(String value, String expected) {
        assertThat(LookupKeys.makeKey(value)).isEqualTo(expected);
    }
}
