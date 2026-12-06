package com.manish.consistency.service.document;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.manish.consistency.client.FakeLlmClient;
import com.manish.consistency.client.FakeLlmClient.ScriptedFact;
import com.manish.consistency.client.LlmRequest;
import com.manish.consistency.dto.ConflictResponse;
import com.manish.consistency.dto.FactResponse;
import com.manish.consistency.model.conflict.ConflictScope;
import com.manish.consistency.service.conflict.ConflictService;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Builds review scenarios for integration tests through the real pipeline (upload → text → facts → detection, all
 * synchronous in tests), with a scripted LLM. Every subject is made of random words, so its facts never match facts
 * of any other test in the shared schema, even once they are CURRENT.
 */
public final class ReviewScenario {

	public static final String ANALYST = "Jane Doe";
	public static final String RATIONALE = "Both state the same figure with different values.";

	private final DocumentService documentService;
	private final DocumentDecisionService decisionService;
	private final ConflictService conflictService;
	private final FakeLlmClient llm;
	private final long workspaceId;
	private final List<ScriptedFact> scripted = new CopyOnWriteArrayList<>();
	private volatile Function<LlmRequest, String> judge;

	public ReviewScenario(DocumentService documentService, DocumentDecisionService decisionService,
			ConflictService conflictService, FakeLlmClient llm, long workspaceId) {
		this.documentService = documentService;
		this.decisionService = decisionService;
		this.conflictService = conflictService;
		this.llm = llm;
		this.workspaceId = workspaceId;
		this.judge = request -> FakeLlmClient.verdicts(request, "CONTRADICTION", 0.9, RATIONALE);
		llm.respondWith(request -> FakeLlmClient.isJudge(request) ? judge.apply(request)
				: FakeLlmClient.facts(request, scripted));
	}

	/** What a fact is about: an entity and an attribute made of random words. */
	public record Subject(String entity, String attribute) {

		public String quote(String value) {
			return "The " + entity + " " + attribute + " is " + value + ".";
		}
	}

	public Subject subject() {
		return new Subject(word() + " " + word(), word());
	}

	/** Replaces the judge's reply (default: CONTRADICTION at 0.9 for every pair). */
	public void judgeWith(Function<LlmRequest, String> reply) {
		this.judge = reply;
	}

	/** Uploads a document with one paragraph (and one money fact) per value; returns its id. */
	public long upload(String filename, Subject subject, String... values) {
		List<String> paragraphs = new ArrayList<>();
		for (String value : values) {
			String quote = subject.quote(value);
			scripted.add(new ScriptedFact(quote, subject.entity(), subject.attribute(), value, "MONEY"));
			paragraphs.add(quote);
		}
		paragraphs.add("Reference " + UUID.randomUUID());
		byte[] content = TestFiles.docxParagraphs(paragraphs.toArray(String[]::new));
		return documentService.upload(workspaceId, new MockMultipartFile("file", filename, null, content), ANALYST)
				.id();
	}

	/** Uploads a document with no conflicts and accepts it, so its facts become CURRENT; returns its id. */
	public long uploadAccepted(String filename, Subject subject, String... values) {
		long id = upload(filename, subject, values);
		decisionService.accept(id, ANALYST);
		return id;
	}

	/** The id of the document's fact with this value. */
	public long factId(long documentId, String valueText) {
		return documentService.listFacts(documentId).stream()
				.filter(fact -> fact.valueText().equals(valueText))
				.map(FactResponse::id)
				.findFirst().orElseThrow(() -> new AssertionError("no fact " + valueText + " in " + documentId));
	}

	/** The document's only conflict of this scope with these two facts (in either order). */
	public ConflictResponse conflict(long documentId, long factA, long factB) {
		return conflictService.listForDocument(documentId).stream()
				.filter(c -> (c.fact().fact().id() == factA && c.otherFact().fact().id() == factB)
						|| (c.fact().fact().id() == factB && c.otherFact().fact().id() == factA))
				.findFirst().orElseThrow(() -> new AssertionError("no conflict " + factA + "/" + factB));
	}

	/** The document's only conflict of this scope. */
	public ConflictResponse onlyConflict(long documentId, ConflictScope scope) {
		List<ConflictResponse> matching = conflictService.listForDocument(documentId).stream()
				.filter(c -> c.scope() == scope).toList();
		if (matching.size() != 1) {
			throw new AssertionError("expected one " + scope + " conflict but found " + matching.size());
		}
		return matching.get(0);
	}

	/** A random word of letters only (digits would be dropped from terms), never ending in "s". */
	private static String word() {
		StringBuilder word = new StringBuilder();
		for (char c : UUID.randomUUID().toString().replace("-", "").substring(0, 10).toCharArray()) {
			word.append((char) ('g' + Character.digit(c, 16)));
		}
		return word.append('k').toString();
	}
}
