package dev.codespire.worksource.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.context.github.GitHubIssueConfig;
import dev.codespire.worksource.*;
import java.net.URI;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import static com.github.tomakehurst.wiremock.client.WireMock.*;

abstract class GitHubWorkSourceFixture {
    final ObjectMapper mapper = new ObjectMapper();
    WireMockServer api;
    GitHubWorkSource source;
    WorkIssueLocation issue;
    final String scope = "TEST-owner/TEST-repo";
    final String path = "/repos/TEST-owner/TEST-repo/issues/42";
    @BeforeEach void setup() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort()); api.start();
        api.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(okJson("{\"id\":10001,\"full_name\":\"" + scope + "\",\"html_url\":\"" + api.baseUrl() + "/" + scope + "\"}")));
        source = new GitHubWorkSource(config(), mapper, "10001", scope);
        issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB, api.baseUrl(), "10001", "50001"), "42", URI.create(api.baseUrl() + "/" + scope + "/issues/42"));
        api.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        timeline(1, mapper.createArrayNode().add(event(101,"labeled",900123,0)), null);
        api.stubFor(get(urlEqualTo(path+"/comments?per_page=100&page=1")).willReturn(okJson("[]")));
    }
    @AfterEach void stop() { api.stop(); }
    GitHubIssueConfig config() { return new GitHubIssueConfig(api.baseUrl(),"bearer","TEST-token",Set.of(scope)); }
    ObjectNode ticket() {
        ObjectNode node = mapper.createObjectNode().put("id",50001).put("number",42)
                .put("repository_url",api.baseUrl()+"/repos/"+scope).put("title","TEST-ticket")
                .put("body","TEST-body").put("state","open").put("updated_at","2026-09-13T12:00:00Z");
        node.putArray("labels").addObject().put("name","TEST-suggest"); return node;
    }
    ObjectNode event(int id,String kind,int actor,int second) {
        ObjectNode node=mapper.createObjectNode().put("id",id).put("event",kind)
                .put("created_at",String.format("2026-09-13T12:00:%02dZ",second));
        node.putObject("actor").put("id",actor); node.putObject("label").put("name","TEST-suggest"); return node;
    }
    void timeline(int page,ArrayNode events,String next) {
        var response=okJson(events.toString()); if(next!=null)response.withHeader("Link","<"+next+">; rel=\"next\"");
        api.stubFor(get(urlEqualTo(path+"/timeline?per_page=100&page="+page)).willReturn(response));
    }

    String listing(int page) {
        return "/repos/" + scope + "/issues?state=open&sort=created&direction=asc&per_page=100&page=" + page;
    }
}
