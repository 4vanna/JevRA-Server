package com.jevra.server.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jevra.server.ai.dto.AiNormalizeRequest;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class ReplayAiNormalizeClientTests {

    private final ReplayAiNormalizeClient client = new ReplayAiNormalizeClient(JsonMapper.builder().build());

    @Test
    void bundledResponsesKeepEmployeeIdsAndLinkMentionsToThisUpload() throws Exception {
        String roster = new ClassPathResource("sample-data/employees.csv").getContentAsString(StandardCharsets.UTF_8);
        for (String line : roster.lines().skip(1).toList()) {
            String member = line.split(",")[0];
            String file = "file-test-" + member;
            String md = new ClassPathResource("sample-data/" + member + ".md").getContentAsString(StandardCharsets.UTF_8);
            var result = client.normalize(new AiNormalizeRequest(file, member, md)).response();
            assertThat(result.fileId()).isEqualTo(file);
            assertThat(result.memberId()).isEqualTo(member);
            Set<String> rowIds = new HashSet<>();
            for (var row : result.preprocessed().get("sourceRows")) {
                assertThat(row.get("fileId").asString()).isEqualTo(file);
                assertThat(row.get("memberId").asString()).isEqualTo(member);
                rowIds.add(row.get("id").asString());
            }
            assertThat(result.normalized().mentions()).isNotEmpty().allSatisfy(mention -> {
                assertThat(mention.mentionId()).startsWith(file + ":");
                assertThat(rowIds).contains(mention.rowId());
            });
        }
    }

    @Test
    void replayRequiresTheSampleLoadProfile() {
        assertThatThrownBy(() -> new AiNormalizeConfig().replayAiNormalizeClient(
                JsonMapper.builder().build(), new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sample-load");
    }

    @Test
    void rejectsAMarkdownThatDoesNotBelongToTheRecording() {
        assertThatThrownBy(() -> client.normalize(new AiNormalizeRequest("file-test", "V021", "다른 경력")))
                .isInstanceOf(AiNormalizeException.class);
    }
}
