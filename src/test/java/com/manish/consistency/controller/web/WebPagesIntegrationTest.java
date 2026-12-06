package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.service.document.TestFiles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@IntegrationTest
class WebPagesIntegrationTest {

	@Autowired
	private MockMvcTester mvc;

	@Test
	void pageWithoutNameRedirectsToAnalystForm() {
		assertThat(mvc.get().uri("/"))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/analyst?next=%2F");
	}

	@Test
	void redirectEncodesQueryCharactersInNext() {
		// '&' and '=' are encoded, so the whole original path and query arrive as the single 'next' value.
		assertThat(mvc.get().uri("/audit?a=1&b=2"))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/analyst?next=%2Faudit%3Fa%3D1%26b%3D2");
	}

	@Test
	void analystFormKeepsDecodedNext() {
		assertThat(mvc.get().uri("/analyst").param("next", "/audit?a=1&b=2"))
				.hasStatusOk()
				.bodyText().contains("value=\"/audit?a=1&amp;b=2\"");
	}

	@Test
	void invalidNameReShowsFormWithError() {
		assertThat(mvc.post().uri("/analyst").param("name", " J ").param("next", "/"))
				.hasStatusOk()
				.hasViewName("analyst")
				.bodyText().contains("between 2 and 60 characters");
	}

	@Test
	void afterGivingNameDocumentsPageShowsIt() {
		MockHttpSession session = new MockHttpSession();

		assertThat(mvc.post().uri("/analyst").session(session).param("name", "  Jane   Doe ").param("next", "/audit"))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/audit");

		assertThat(mvc.get().uri("/").session(session))
				.hasStatusOk()
				.bodyText()
				.contains("Working as")
				.contains("Jane Doe");
	}

	@Test
	void uploadThroughPageShowsDocumentInTableAndAuditLog() {
		MockHttpSession session = signedIn("Page Tester");
		String filename = "page-upload-" + TestFiles.unique().substring(0, 8) + ".pdf";
		MockMultipartFile file = new MockMultipartFile("file", filename, "application/pdf",
				TestFiles.pdf(TestFiles.unique()));

		assertThat(mvc.post().uri("/documents").session(session).multipart().file(file))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/")
				.flash().containsKey("successMessage");

		assertThat(mvc.get().uri("/").session(session))
				.hasStatusOk()
				.bodyText()
				.contains(filename)
				.contains("Page Tester");

		assertThat(mvc.get().uri("/audit").session(session))
				.hasStatusOk()
				.bodyText()
				.contains("DOCUMENT UPLOADED")
				.contains(filename);
	}

	@Test
	void unsupportedUploadThroughPageShowsError() {
		MockHttpSession session = signedIn("Page Tester");
		MockMultipartFile file = new MockMultipartFile("file", "notes.txt", "text/plain", "hello".getBytes());

		assertThat(mvc.post().uri("/documents").session(session).multipart().file(file))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/")
				.flash().containsKey("errorMessage");
	}

	@Test
	void storageFailureThroughPageShowsErrorInsteadOfJson() {
		MockHttpSession session = signedIn("Page Tester");
		MockMultipartFile unreadable = new MockMultipartFile("file", "report.pdf", "application/pdf",
				TestFiles.pdf(TestFiles.unique())) {
			@Override
			public InputStream getInputStream() throws IOException {
				throw new IOException("simulated disk failure");
			}
		};

		assertThat(mvc.post().uri("/documents").session(session).multipart().file(unreadable))
				.hasStatus3xxRedirection()
				.hasRedirectedUrl("/")
				.flash().containsEntry("errorMessage", "The file could not be stored. Please try again.");
	}

	private MockHttpSession signedIn(String name) {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(AnalystSession.ATTRIBUTE, name);
		return session;
	}
}
