package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

abstract class WorkTitleAccessFixture extends WorkItemTitleFixture {
    int reads(String url) {
        return forge.findAll(getRequestedFor(urlEqualTo(url))).size();
    }

    StubMapping answer(String url, ResponseDefinitionBuilder response) {
        return forge.stubFor(get(urlEqualTo(url)).willReturn(response));
    }
}
