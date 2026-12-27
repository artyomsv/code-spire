package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Check runs are read in offset pages: rows that move between two pages may hide a run, so the read fails. */
class GitHubHeadChecksTest {

    private static final String HEAD = "b".repeat(40);
    private static final String COMMIT = "/repos/TEST-owner/TEST-repo/commits/" + HEAD;
    private WireMockServer api;
    private GitHubClient client;

    @BeforeEach
    void start() {
        api = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        api.start();
        client = new GitHubClient(new GitHubConfig(api.baseUrl(), "TEST-token", "TEST-secret"), new ObjectMapper());
        api.stubFor(get(urlPathEqualTo(COMMIT + "/status")).willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
    }

    @AfterEach
    void stop() {
        api.stop();
    }

    /** One page with the runs of {@code ids}, and the total GitHub reports with it. */
    private void page(int number, int total, LongStream ids) {
        String rows = ids.mapToObj(id -> "{\"id\":" + id + ",\"name\":\"TEST-" + id
                + "\",\"status\":\"completed\",\"conclusion\":\"success\"}").collect(Collectors.joining(","));
        api.stubFor(get(urlPathEqualTo(COMMIT + "/check-runs")).withQueryParam("page", equalTo("" + number))
                .willReturn(okJson("{\"total_count\":" + total + ",\"check_runs\":[" + rows + "]}")));
    }

    private GitHubHeadChecks.Read read() {
        return GitHubHeadChecks.read(client, new RepoRef("TEST-owner", "TEST-repo"), HEAD);
    }

    @Test
    void everyPageIsRead() {
        page(1, 102, LongStream.rangeClosed(1, 100));
        page(2, 102, LongStream.rangeClosed(101, 102));
        assertEquals(102, read().runs().size());
        assertTrue(read().complete());
    }

    /** 102 rows for a total of 102, but run 100 came twice and one run never came. */
    @Test
    void aRunSentTwiceFailsTheRead() {
        page(1, 102, LongStream.rangeClosed(1, 100));
        page(2, 102, LongStream.rangeClosed(100, 101));
        assertThrows(IllegalStateException.class, this::read);
    }

    @Test
    void fewerRunsThanReportedFailTheRead() {
        page(1, 102, LongStream.rangeClosed(1, 100));
        page(2, 102, LongStream.of(102));
        assertThrows(IllegalStateException.class, this::read);
    }
}
