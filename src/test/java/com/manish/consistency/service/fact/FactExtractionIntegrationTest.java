package com.manish.consistency.service.fact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.controller.web.AnalystSessionTestSupport;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.exception.LlmUnavailableException;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.model.fact.FactCategory;
import com.manish.consistency.model.fact.FactSource;
import com.manish.consistency.model.fact.FactStatus;
import com.manish.consistency.model.fact.FactValueType;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.service.document.DocumentService;
import com.manish.consistency.service.document.TestFiles;
import com.manish.consistency.service.text.TextExtractionService;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Upload → text extraction → fact extraction (synchronous in tests) with a scripted LLM: stored facts, document
 * status, audit events, the REST endpoint and the document page.
 */
@IntegrationTest
class FactExtractionIntegrationTest {

	private static final String REVENUE = "Example Ltd reported revenue of £12.1m for FY2025.";

	@Autowired
	private DocumentService documentService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private FakeLlmClient llm;

	@Autowired
	private MockMvcTester mvc;

	private long workspaceId;

	@BeforeEach
	void setUp() {
		workspaceId = workspaceService.defaultWorkspaceId();
		llm.reset();
	}

	@AfterEach
	void tearDown() {
		llm.reset();
	}

	@Test
	void proseFactsAreCheckedNormalisedAndStoredAsPending() {
		llm.respondWith(FactExtractionIntegrationTest::revenueFact);
		long id = upload("results.docx", TestFiles.docxParagraphs(REVENUE, "Reference " + TestFiles.unique()));

		List<FactResponse> facts = documentService.listFacts(id);

		assertThat(facts).singleElement().satisfies(fact -> {
			assertThat(fact.category()).isEqualTo(FactCategory.FINANCIAL);
			assertThat(fact.entity()).isEqualTo("Example Ltd");
			assertThat(fact.attribute()).isEqualTo("revenue");
			assertThat(fact.attributeKey()).isEqualTo("revenue");
			assertThat(fact.qualifier()).isEqualTo("FY2025");
			assertThat(fact.valueText()).isEqualTo("£12.1m");
			assertThat(fact.valueType()).isEqualTo(FactValueType.MONEY);
			assertThat(fact.valueNumber()).isEqualByComparingTo("12100000");
			assertThat(fact.valueUnit()).isEqualTo("GBP");
			assertThat(fact.quote()).isEqualTo("reported revenue of £12.1m for FY2025");
			assertThat(fact.locationLabel()).isEqualTo("¶1");
			assertThat(fact.source()).isEqualTo(FactSource.LLM);
			assertThat(fact.status()).isEqualTo(FactStatus.PENDING);
		});
		// Conflict detection follows in the same flow; with one fact there is nothing to compare.
		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		List<AuditEvent> events = auditEventRepository.findByDocumentIdOrderByIdAsc(id);
		assertThat(events).extracting(AuditEvent::getEventType).containsExactly(AuditEventType.DOCUMENT_UPLOADED,
				AuditEventType.DOCUMENT_EXTRACTED, AuditEventType.FACTS_EXTRACTED, AuditEventType.CONFLICTS_DETECTED);
		assertThat(events.get(2).getActor()).isEqualTo(TextExtractionService.SYSTEM_ACTOR);
		assertThat(events.get(2).getPayload()).contains("\"factCount\"").doesNotContain("12.1");
		assertThat(llm.requests()).singleElement().satisfies(request -> {
			assertThat(request.userPrompt()).contains("location=\"¶1\"");
			assertThat(request.hasOutputSchema()).isTrue();
		});
	}

	@Test
	void factsAreAvailableOverRestAndOnTheDocumentPage() {
		llm.respondWith(FactExtractionIntegrationTest::revenueFact);
		long id = upload("page.docx", TestFiles.docxParagraphs(REVENUE, TestFiles.unique()));

		assertThat(mvc.get().uri("/api/v1/documents/{id}/facts", id))
				.hasStatusOk()
				.bodyJson()
				.hasPathSatisfying("$[0].valueNumber", v -> v.assertThat().isEqualTo(12100000))
				.hasPathSatisfying("$[0].valueUnit", v -> v.assertThat().isEqualTo("GBP"))
				.hasPathSatisfying("$[0].locationLabel", v -> v.assertThat().isEqualTo("¶1"))
				.hasPathSatisfying("$[0].status", v -> v.assertThat().isEqualTo("PENDING"));
		assertThat(mvc.get().uri("/api/v1/documents/{id}/facts", 999_999)).hasStatus(404);
		// The page shows only a collapsed row; the facts load from their fragment when it is opened.
		assertThat(mvc.get().uri("/documents/{id}", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("Show 1 extracted fact")
				.doesNotContain("reported revenue of £12.1m for FY2025");
		assertThat(mvc.get().uri("/documents/{id}/facts", id).session(AnalystSessionTestSupport.signedIn("Page Tester")))
				.hasStatusOk()
				.bodyText()
				.contains("From the text", "Financial", "£12.1m", "12,100,000 GBP",
						"reported revenue of £12.1m for FY2025");
	}

	@Test
	void spreadsheetFactsComeFromCellsWithoutTheLlm() {
		String marker = TestFiles.unique();
		long id = upload("figures.xlsx", TestFiles.xlsx(marker));

		assertThat(documentService.listFacts(id)).singleElement().satisfies(fact -> {
			assertThat(fact.source()).isEqualTo(FactSource.SPREADSHEET);
			assertThat(fact.attribute()).isEqualTo(marker);
			assertThat(fact.qualifier()).isEqualTo("Value");
			assertThat(fact.valueType()).isEqualTo(FactValueType.NUMBER);
			assertThat(fact.valueNumber()).isEqualByComparingTo("42");
			assertThat(fact.quote()).isEqualTo("Value: 42");
			assertThat(fact.entity()).isEqualTo("Data");
		});
		assertThat(llm.requests()).isEmpty();
		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
	}

	@Test
	void replyThatStaysUnreadableFailsTheDocumentAfterOneRetry() {
		llm.respondWith(request -> "I found these facts: revenue £12.1m");
		long id = upload("bad.docx", TestFiles.docxParagraphs(REVENUE, TestFiles.unique()));

		DocumentResponse document = documentService.get(id);
		assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
		assertThat(document.failureReason()).isEqualTo(LlmFactExtractor.UNREADABLE);
		assertThat(llm.requests()).hasSize(2);
		assertThat(llm.evictions()).hasSize(2).allSatisfy(evicted -> assertThat(evicted).isEqualTo(llm.requests().get(0)));
		assertThat(documentService.listFacts(id)).isEmpty();
		assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(id)).extracting(AuditEvent::getEventType)
				.containsExactly(AuditEventType.DOCUMENT_UPLOADED, AuditEventType.DOCUMENT_EXTRACTED,
						AuditEventType.FACT_EXTRACTION_FAILED);
	}

	@Test
	void unavailableLlmFailsTheDocumentWithAClearReason() {
		llm.respondWith(request -> {
			throw new LlmUnavailableException("LLM calls are disabled.");
		});
		long id = upload("offline.docx", TestFiles.docxParagraphs(REVENUE, TestFiles.unique()));

		DocumentResponse document = documentService.get(id);
		assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
		assertThat(document.failureReason()).isEqualTo(FactExtractionService.LLM_UNAVAILABLE + "LLM calls are disabled.");
		assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(id)).extracting(AuditEvent::getEventType)
				.endsWith(AuditEventType.FACT_EXTRACTION_FAILED);
	}

	@Test
	void failedLlmCallFailsTheDocument() {
		llm.respondWith(request -> {
			throw new LlmCallException("The reply was truncated at 8192 output tokens");
		});
		long id = upload("long.docx", TestFiles.docxParagraphs(REVENUE, TestFiles.unique()));

		assertThat(documentService.get(id).failureReason())
				.isEqualTo("Fact extraction failed: The reply was truncated at 8192 output tokens");
		assertThat(llm.evictions()).as("a failed call is never cached, so nothing to evict").isEmpty();
	}

	/** A fact for the first chunk of the request, quoting part of its revenue sentence. */
	private static String revenueFact(LlmRequest request) {
		long chunkId = FakeLlmClient.chunkIds(request).get(0);
		return "{\"facts\":[{\"chunkId\":" + chunkId + ",\"category\":\"FINANCIAL\",\"entity\":\"Example Ltd\","
				+ "\"attribute\":\"revenue\",\"qualifier\":\"FY2025\",\"valueText\":\"£12.1m\","
				+ "\"valueType\":\"MONEY\",\"quote\":\"reported revenue of £12.1m for FY2025\"}]}";
	}

	private long upload(String filename, byte[] content) {
		return documentService.upload(workspaceId, new MockMultipartFile("file", filename, null, content), "Jane Doe")
				.id();
	}
}
