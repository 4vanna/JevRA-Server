package com.jevra.server.profile.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalProfileFileStorageTests {

    @TempDir
    Path root;

    LocalProfileFileStorage storage;

    @BeforeEach
    void setUp() {
        storage = new LocalProfileFileStorage(root, "jevra-profile-files");
    }

    @Test
    void 저장하면_키를_돌려주고_그_키로_읽고_지울수있다() throws Exception {
        byte[] content = "# 경력\n- Java".getBytes(StandardCharsets.UTF_8);

        String key = storage.save("V001", "file_01", content);

        assertThat(key).isEqualTo("jevra-profile-files/V001/file_01.md");
        assertThat(Files.exists(root.resolve(key))).isTrue();
        assertThat(storage.load(key)).isEqualTo(content);

        storage.delete(key);
        assertThatThrownBy(() -> storage.load(key)).isInstanceOf(ProfileFileNotFoundException.class);
        // 없는 키를 지워도 오류가 나지 않는다.
        storage.delete(key);
    }

    @Test
    void 같은_키로_다시_저장하면_덮어쓴다() {
        storage.save("V001", "file_01", "old".getBytes(StandardCharsets.UTF_8));
        String key = storage.save("V001", "file_01", "new".getBytes(StandardCharsets.UTF_8));

        assertThat(new String(storage.load(key), StandardCharsets.UTF_8)).isEqualTo("new");
    }

    @Test
    void 경로를_벗어나는_ID와_키는_거부한다() {
        byte[] content = "x".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> storage.save("../etc", "file_01", content))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.save("V001", "a/b", content))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.load("jevra-profile-files/../../secret.md"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.load("other-prefix/V001/file_01.md"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.delete("jevra-profile-files/V001/file_01.txt"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
