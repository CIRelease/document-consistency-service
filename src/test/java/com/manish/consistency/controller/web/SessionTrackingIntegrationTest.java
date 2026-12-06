package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.manish.consistency.service.storage.TempStorageDirectoryInitializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/**
 * Runs against a real embedded Tomcat, because MockMvc does not rewrite URLs with session IDs.
 * <p>
 * Regression test: on the first request of a session Tomcat used to append {@code ;jsessionid=...} to the
 * redirect after the analyst form, and Spring's path matching then answered "/;jsessionid=..." with a 404.
 * <p>
 * Not {@code @IntegrationTest}: it needs a real server, and it does not clean the schema (it only reads the
 * migrated schema), so it does not disturb the shared integration-test context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TempStorageDirectoryInitializer.class)
class SessionTrackingIntegrationTest {

	@LocalServerPort
	private int port;

	private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

	@Test
	void firstRedirectAfterAnalystFormHasNoSessionIdInUrlAndLandsOnDocumentsPage()
			throws IOException, InterruptedException {
		// First request of a new session: no cookie sent yet, which is when Tomcat would rewrite the URL.
		HttpResponse<String> submit = client.send(HttpRequest.newBuilder(url("/analyst"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString("name=Jane+Doe&next=%2F"))
				.build(), HttpResponse.BodyHandlers.ofString());

		assertThat(submit.statusCode()).isEqualTo(302);
		String location = submit.headers().firstValue("Location").orElseThrow();
		assertThat(location).doesNotContainIgnoringCase("jsessionid");
		String cookie = submit.headers().firstValue("Set-Cookie").orElseThrow();
		assertThat(cookie).startsWith("JSESSIONID=");

		HttpResponse<String> page = client.send(HttpRequest.newBuilder(url("/").resolve(location))
				.header("Cookie", cookie.substring(0, cookie.indexOf(';')))
				.GET()
				.build(), HttpResponse.BodyHandlers.ofString());

		assertThat(page.statusCode()).isEqualTo(200);
		assertThat(page.body()).contains("Working as").contains("Jane Doe");
	}

	private URI url(String path) {
		return URI.create("http://localhost:" + port + path);
	}
}
