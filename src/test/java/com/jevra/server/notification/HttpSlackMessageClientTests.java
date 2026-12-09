package com.jevra.server.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.jevra.server.notification.SlackMessageClient.SlackApiException;
import com.jevra.server.notification.SlackMessageClient.SlackUserRef;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpSlackMessageClientTests {

    private static final SlackMessage MESSAGE = new SlackMessage(
            "[JevRA] 제목",
            List.of("프로젝트: A&B <신규>"),
            "JevRA에서 열기",
            "https://jevra.example/#/career/upload"
    );

    private MockRestServiceServer server;
    private HttpSlackMessageClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://slack.com/api");
        this.server = MockRestServiceServer.bindTo(builder).build();
        this.client = new HttpSlackMessageClient("xoxb-test-token", builder.build());
    }

    @Test
    void postDirectMessage는_DM_채널을_열고_메시지를_발송한다() {
        server.expect(requestTo("https://slack.com/api/conversations.open"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer xoxb-test-token"))
                .andRespond(withSuccess("{\"ok\":true,\"channel\":{\"id\":\"D12345\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://slack.com/api/chat.postMessage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.channel").value("D12345"))
                .andExpect(jsonPath("$.text").value("[JevRA] 제목\n- 프로젝트: A&B <신규>\n- JevRA에서 열기: https://jevra.example/#/career/upload"))
                .andExpect(jsonPath("$.blocks[0].type").value("section"))
                .andExpect(jsonPath("$.blocks[0].text.type").value("mrkdwn"))
                .andExpect(jsonPath("$.blocks[0].text.text").value("*[JevRA] 제목*\n• 프로젝트: A&amp;B &lt;신규&gt;"))
                .andExpect(jsonPath("$.blocks[1].type").value("actions"))
                .andExpect(jsonPath("$.blocks[1].elements[0].type").value("button"))
                .andExpect(jsonPath("$.blocks[1].elements[0].text.text").value("JevRA에서 열기"))
                .andExpect(jsonPath("$.blocks[1].elements[0].url").value("https://jevra.example/#/career/upload"))
                .andRespond(withSuccess("{\"ok\":true,\"ts\":\"1700000000.123456\"}", MediaType.APPLICATION_JSON));

        String ts = client.postDirectMessage("U12345", MESSAGE);
        assertThat(ts).isEqualTo("1700000000.123456");
        server.verify();
    }

    @Test
    void HTTP_200이어도_ok가_false이면_예외를_던진다() {
        server.expect(requestTo("https://slack.com/api/chat.postMessage"))
                .andRespond(withSuccess("{\"ok\":false,\"error\":\"not_in_channel\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.postChannelMessage("C01", MESSAGE))
                .isInstanceOf(SlackApiException.class)
                .hasMessageContaining("not_in_channel");
    }

    @Test
    void botTeamId는_auth_test를_한번만_호출하고_결과를_캐시한다() {
        server.expect(requestTo("https://slack.com/api/auth.test"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer xoxb-test-token"))
                .andRespond(withSuccess("{\"ok\":true,\"team_id\":\"T01BOT\",\"user_id\":\"UBOT\"}", MediaType.APPLICATION_JSON));

        assertThat(client.botTeamId()).contains("T01BOT");
        assertThat(client.botTeamId()).contains("T01BOT");
        server.verify();
    }

    @Test
    void lookupUserByEmail은_정상_조회와_users_not_found를_구분한다() {
        server.expect(requestTo("https://slack.com/api/users.lookupByEmail?email=a@sk.com"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"ok\":true,\"user\":{\"id\":\"U99\",\"team_id\":\"T77\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://slack.com/api/users.lookupByEmail?email=none@sk.com"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"ok\":false,\"error\":\"users_not_found\"}", MediaType.APPLICATION_JSON));

        assertThat(client.lookupUserByEmail("a@sk.com"))
                .contains(new SlackUserRef("T77", "U99"));
        assertThat(client.lookupUserByEmail("none@sk.com"))
                .isEqualTo(Optional.empty());
        server.verify();
    }
}
