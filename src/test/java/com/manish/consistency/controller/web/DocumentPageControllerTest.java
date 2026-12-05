package com.manish.consistency.controller.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(DocumentPageController.class)
class DocumentPageControllerTest {

	@Autowired
	private MockMvcTester mvc;

	@Test
	void documentsPageRendersWithNavigation() {
		assertThat(mvc.get().uri("/"))
				.hasStatusOk()
				.hasViewName("documents")
				.bodyText()
				.contains("<h1>Documents</h1>")
				.contains("Audit log")
				.contains("No documents yet.");
	}
}
