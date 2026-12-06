package com.manish.consistency.service.document;

import static com.manish.consistency.service.document.ReviewScenario.ANALYST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.manish.consistency.IntegrationTest;
import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.DocumentResponse;
import com.manish.consistency.dto.ResolutionRequest;
import com.manish.consistency.exception.InvalidStateException;
import com.manish.consistency.exception.LlmCallException;
import com.manish.consistency.model.audit.AuditEvent;
import com.manish.consistency.model.audit.AuditEventType;
import com.manish.consistency.model.conflict.ConflictResolution;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.model.conflict.ConflictStatus;
import com.manish.consistency.model.document.DocumentStatus;
import com.manish.consistency.repository.AuditEventRepository;
import com.manish.consistency.service.conflict.ConflictResolutionService;
import com.manish.consistency.service.conflict.ConflictService;
import com.manish.consistency.service.document.ReviewScenario.Subject;
import com.manish.consistency.service.workspace.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Resolving conflicts and deciding documents, through the real pipeline: the effect of every resolution on fact
 * statuses at accept, what blocks an accept, reject, the concurrency guard and the audit trail. Also covers
 * {@link ConflictResolutionService}.
 */
@IntegrationTest
class DocumentDecisionIntegrationTest {

	@Autowired
	private DocumentService documentService;

	@Autowired
	private DocumentDecisionService decisionService;

	@Autowired
	private ConflictResolutionService resolutionService;

	@Autowired
	private ConflictService conflictService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private AuditEventRepository auditEventRepository;

	@Autowired
	private FakeLlmClient llm;

	@Autowired
	private JdbcTemplate jdbc;

	private ReviewScenario scenario;

	@BeforeEach
	void setUp() {
		llm.reset();
		scenario = new ReviewScenario(documentService, decisionService, conflictService, llm,
				workspaceService.defaultWorkspaceId());
	}

	@AfterEach
	void tearDown() {
		llm.reset();
	}

	@Test
	void keepNewMakesTheNewFactCurrentAndSupersedesTheExistingOne() {
		Subject subject = scenario.subject();
		long existingDoc = scenario.uploadAccepted("rates-2025.docx", subject, "£30");
		long existing = scenario.factId(existingDoc, "£30");
		long id = scenario.upload("rates-2026.docx", subject, "£35");
		long fact = scenario.factId(id, "£35");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.CROSS_DOCUMENT);

		resolve(conflict, ConflictResolution.KEEP_NEW, null);
		DocumentResponse accepted = decisionService.accept(id, ANALYST);

		assertThat(accepted.status()).isEqualTo(DocumentStatus.ACCEPTED);
		assertThat(accepted.decidedBy()).isEqualTo(ANALYST);
		assertThat(accepted.decidedAt()).isNotNull();
		assertThat(status(fact)).isEqualTo("CURRENT");
		assertThat(status(existing)).isEqualTo("SUPERSEDED");
		assertThat(supersededBy(existing)).isEqualTo(fact);
		assertThat(compact(lastEvent(id, AuditEventType.DOCUMENT_ACCEPTED).getPayload()))
				.contains("\"factsCurrent\":1", "\"factsIncorrect\":0", "\"factsSuperseded\":1");
	}

	@Test
	void keepExistingMakesTheNewFactIncorrectAndLeavesTheRepositoryAlone() {
		Subject subject = scenario.subject();
		long existing = scenario.factId(scenario.uploadAccepted("a.docx", subject, "£30"), "£30");
		long id = scenario.upload("b.docx", subject, "£35");

		resolve(scenario.onlyConflict(id, ConflictScope.CROSS_DOCUMENT), ConflictResolution.KEEP_EXISTING, null);
		decisionService.accept(id, ANALYST);

		assertThat(status(scenario.factId(id, "£35"))).isEqualTo("INCORRECT");
		assertThat(status(existing)).isEqualTo("CURRENT");
		assertThat(supersededBy(existing)).isNull();
	}

	@Test
	void keepThisKeepsTheChosenFactAndMakesTheOtherIncorrect() {
		Subject subject = scenario.subject();
		long id = scenario.upload("handbook.docx", subject, "£35", "£30");
		long body = scenario.factId(id, "£35");
		long appendix = scenario.factId(id, "£30");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT);

		resolve(conflict, ConflictResolution.KEEP_THIS, appendix);
		decisionService.accept(id, ANALYST);

		assertThat(status(appendix)).isEqualTo("CURRENT");
		assertThat(status(body)).isEqualTo("INCORRECT");
	}

	@Test
	void bothValidAndNotAConflictKeepBothFacts() {
		Subject cross = scenario.subject();
		long existing = scenario.factId(scenario.uploadAccepted("a.docx", cross, "£30"), "£30");
		long crossDoc = scenario.upload("b.docx", cross, "£35");
		resolve(scenario.onlyConflict(crossDoc, ConflictScope.CROSS_DOCUMENT), ConflictResolution.BOTH_VALID, null);
		decisionService.accept(crossDoc, ANALYST);

		Subject within = scenario.subject();
		long withinDoc = scenario.upload("c.docx", within, "£35", "£30");
		resolve(scenario.onlyConflict(withinDoc, ConflictScope.WITHIN_DOCUMENT), ConflictResolution.NOT_A_CONFLICT,
				null);
		decisionService.accept(withinDoc, ANALYST);

		assertThat(status(scenario.factId(crossDoc, "£35"))).isEqualTo("CURRENT");
		assertThat(status(existing)).isEqualTo("CURRENT");
		assertThat(status(scenario.factId(withinDoc, "£35"))).isEqualTo("CURRENT");
		assertThat(status(scenario.factId(withinDoc, "£30"))).isEqualTo("CURRENT");
	}

	@Test
	void anOpenConflictBlocksAcceptAndNothingChanges() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThatThrownBy(() -> decisionService.accept(id, ANALYST))
				.isInstanceOf(InvalidStateException.class)
				.hasMessage("1 conflict is still open. Resolve them before accepting.");
		assertThat(documentService.get(id).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(status(scenario.factId(id, "£35"))).isEqualTo("PENDING");
	}

	@Test
	void aPairTheJudgeNeverAssessedAlsoBlocksAccept() {
		scenario.judgeWith(request -> {
			throw new LlmCallException("LLM call failed with HTTP status 529");
		});
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");

		assertThatThrownBy(() -> decisionService.accept(id, ANALYST))
				.isInstanceOf(InvalidStateException.class)
				.hasMessageContaining("1 conflict is still open (1 not assessed by the judge)");
	}

	@Test
	void aResolutionCanBeChangedBeforeAcceptAndTheLastOneApplies() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		long body = scenario.factId(id, "£35");
		long appendix = scenario.factId(id, "£30");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT);

		resolve(conflict, ConflictResolution.KEEP_THIS, body);
		ConflictResponse changed = resolve(conflict, ConflictResolution.KEEP_THIS, appendix);
		decisionService.accept(id, ANALYST);

		assertThat(changed.resolutionFactId()).isEqualTo(appendix);
		assertThat(changed.status()).isEqualTo(ConflictStatus.RESOLVED);
		assertThat(status(appendix)).isEqualTo("CURRENT");
		assertThat(status(body)).isEqualTo("INCORRECT");
		List<AuditEvent> resolved = events(id, AuditEventType.CONFLICT_RESOLVED);
		assertThat(resolved).hasSize(2).allSatisfy(event -> {
			assertThat(event.getConflictId()).isEqualTo(conflict.id());
			assertThat(event.getActor()).isEqualTo(ANALYST);
		});
		assertThat(compact(resolved.get(1).getPayload()))
				.contains("\"resolution\":\"KEEP_THIS\"", "\"previousResolution\":\"KEEP_THIS\"",
						"\"keptFactId\":" + appendix);
	}

	@Test
	void noResolutionOnceTheDocumentIsDecided() {
		long id = scenario.upload("handbook.docx", scenario.subject(), "£35", "£30");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.WITHIN_DOCUMENT);
		resolve(conflict, ConflictResolution.BOTH_VALID, null);
		decisionService.accept(id, ANALYST);

		assertThatThrownBy(() -> resolve(conflict, ConflictResolution.NOT_A_CONFLICT, null))
				.isInstanceOf(InvalidStateException.class)
				.hasMessageContaining("only while the document is in review");
		assertThatThrownBy(() -> decisionService.accept(id, ANALYST))
				.isInstanceOf(InvalidStateException.class)
				.hasMessageContaining("is ACCEPTED");
	}

	@Test
	void rejectDiscardsTheDocumentsFactsClosesItsConflictsAndLeavesTheRepositoryAlone() {
		Subject subject = scenario.subject();
		long existing = scenario.factId(scenario.uploadAccepted("a.docx", subject, "£30"), "£30");
		long id = scenario.upload("b.docx", subject, "£35");
		long fact = scenario.factId(id, "£35");
		ConflictResponse conflict = scenario.onlyConflict(id, ConflictScope.CROSS_DOCUMENT);

		DocumentResponse rejected = decisionService.reject(id, "  Superseded draft sent by mistake. ", ANALYST);

		assertThat(rejected.status()).isEqualTo(DocumentStatus.REJECTED);
		assertThat(rejected.rejectReason()).isEqualTo("Superseded draft sent by mistake.");
		assertThat(rejected.decidedBy()).isEqualTo(ANALYST);
		assertThat(status(fact)).isEqualTo("DISCARDED");
		assertThat(status(existing)).isEqualTo("CURRENT");
		assertThat(conflictService.listForDocument(id)).singleElement()
				.satisfies(c -> assertThat(c.status()).isEqualTo(ConflictStatus.CLOSED));
		assertThat(conflict.status()).isEqualTo(ConflictStatus.OPEN);
		String payload = compact(lastEvent(id, AuditEventType.DOCUMENT_REJECTED).getPayload());
		assertThat(payload).contains("\"factsDiscarded\":1", "\"conflictsClosed\":1").doesNotContain("draft");
		assertThatThrownBy(() -> decisionService.reject(id, "Again.", ANALYST))
				.isInstanceOf(InvalidStateException.class);
	}

	@Test
	void acceptFailsWhenAFactToSupersedeWasChangedByAnotherDocument() {
		Subject subject = scenario.subject();
		long existing = scenario.factId(scenario.uploadAccepted("a.docx", subject, "£30"), "£30");
		long first = scenario.upload("b.docx", subject, "£35");
		long second = scenario.upload("c.docx", subject, "£40");
		resolve(scenario.onlyConflict(first, ConflictScope.CROSS_DOCUMENT), ConflictResolution.KEEP_NEW, null);
		resolve(scenario.onlyConflict(second, ConflictScope.CROSS_DOCUMENT), ConflictResolution.KEEP_NEW, null);

		decisionService.accept(first, ANALYST);

		assertThatThrownBy(() -> decisionService.accept(second, ANALYST))
				.isInstanceOf(InvalidStateException.class)
				.hasMessageContaining("Fact " + existing + " in a.docx is no longer current");
		assertThat(documentService.get(second).status()).isEqualTo(DocumentStatus.REVIEW_REQUIRED);
		assertThat(status(scenario.factId(second, "£40"))).isEqualTo("PENDING");
		assertThat(supersededBy(existing)).isEqualTo(scenario.factId(first, "£35"));
		assertThat(events(second, AuditEventType.DOCUMENT_ACCEPTED)).isEmpty();
	}

	@Test
	void resolutionsThatKeepAndRejectTheSameFactBlockAccept() {
		Subject subject = scenario.subject();
		long existing = scenario.factId(scenario.uploadAccepted("a.docx", subject, "£30"), "£30");
		long id = scenario.upload("b.docx", subject, "£35", "£40");
		long f = scenario.factId(id, "£35");
		long g = scenario.factId(id, "£40");
		ConflictResponse fVsExisting = scenario.conflict(id, f, existing);
		ConflictResponse fVsG = scenario.conflict(id, f, g);
		resolve(fVsExisting, ConflictResolution.KEEP_NEW, null);
		resolve(fVsG, ConflictResolution.KEEP_THIS, g);
		resolve(scenario.conflict(id, g, existing), ConflictResolution.BOTH_VALID, null);

		assertThatThrownBy(() -> decisionService.accept(id, ANALYST))
				.isInstanceOf(InvalidStateException.class)
				.hasMessageContaining("both keep and reject the same fact")
				.hasMessageContaining(String.valueOf(fVsExisting.id()))
				.hasMessageContaining(String.valueOf(fVsG.id()));
		assertThat(status(existing)).isEqualTo("CURRENT");
	}

	private ConflictResponse resolve(ConflictResponse conflict, ConflictResolution resolution, Long factId) {
		return resolutionService.resolve(conflict.id(), new ResolutionRequest(resolution, factId, null), ANALYST);
	}

	private String status(long factId) {
		return jdbc.queryForObject("SELECT status FROM fact WHERE id = ?", String.class, factId);
	}

	private Long supersededBy(long factId) {
		return jdbc.queryForObject("SELECT superseded_by_fact_id FROM fact WHERE id = ?", Long.class, factId);
	}

	private List<AuditEvent> events(long documentId, AuditEventType type) {
		return auditEventRepository.findByDocumentIdOrderByIdAsc(documentId).stream()
				.filter(event -> event.getEventType() == type).toList();
	}

	private AuditEvent lastEvent(long documentId, AuditEventType type) {
		return events(documentId, type).getLast();
	}

	/** MySQL stores JSON as {"a": 1}; without the spaces, assertions can match "a":1. */
	private static String compact(String json) {
		return json.replace(": ", ":");
	}
}
