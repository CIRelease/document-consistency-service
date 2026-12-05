package com.manish.consistency.client;

import com.manish.consistency.client.PersonalDataMasker.Kind;
import com.manish.consistency.client.PersonalDataMasker.Masking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Masks emails, UK phone numbers and NI numbers in the prompts before anything else sees them (the cache and the
 * API), and restores the real values in the reply. Logs only how many values were masked.
 */
public class PersonalDataMaskingLlmClient implements LlmClient {

	private static final Logger log = LoggerFactory.getLogger(PersonalDataMaskingLlmClient.class);

	private final LlmClient delegate;

	public PersonalDataMaskingLlmClient(LlmClient delegate) {
		this.delegate = delegate;
	}

	@Override
	public LlmResponse complete(LlmRequest request) {
		Masking masking = PersonalDataMasker.mask(request.systemPrompt(), request.userPrompt());
		if (masking.total() > 0) {
			log.debug("Masked personal data before LLM call: emails={} phones={} niNumbers={}",
					masking.count(Kind.EMAIL), masking.count(Kind.PHONE), masking.count(Kind.NINO));
		}
		LlmResponse response = delegate.complete(masked(masking, request));
		return masking.total() == 0 ? response : response.withText(masking.restore(response.text()));
	}

	/** Masks exactly as {@link #complete} does (masking is deterministic), so the delegate sees the same request. */
	@Override
	public void evict(LlmRequest request) {
		delegate.evict(masked(PersonalDataMasker.mask(request.systemPrompt(), request.userPrompt()), request));
	}

	private static LlmRequest masked(Masking masking, LlmRequest request) {
		return request.withPrompts(masking.texts().get(0), masking.texts().get(1));
	}
}
