package com.jevra.server.graph.load;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 구성원 ID → 이름. 전처리 결과에는 이름이 없어 JevRA-AI의 이름 목록을 쓴다.
 *
 * <p>가상 프로필 이름은 AI 평가셋 {@code dev}의 이름 목록으로 정했다 (#134). 운영 PostgreSQL
 * {@code employee.display_name}도 같은 이름이어야 HR 확정 경로와 맞는다.
 */
public final class MemberNames {

    /** JevRA-AI 저장소 기준 이름 목록 경로. */
    public static final String FILE = "data/questions/names_dev.yml";

    private MemberNames() {
    }

    /** 파일이 없으면 빈 목록이다 (이름 자리에 구성원 ID가 들어간다). */
    public static Map<String, String> read(Path file) throws IOException {
        if (!Files.exists(file)) {
            System.out.println("이름 목록이 없어 구성원 ID를 이름으로 씁니다: " + file);
            return Map.of();
        }
        try (var reader = Files.newBufferedReader(file)) {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
            var names = new LinkedHashMap<String, String>();
            if (loaded instanceof Map<?, ?> map) {
                map.forEach((id, name) -> {
                    if (id != null && name != null && !String.valueOf(name).isBlank()) {
                        names.put(String.valueOf(id), String.valueOf(name).strip());
                    }
                });
            }
            return Map.copyOf(names);
        }
    }
}
