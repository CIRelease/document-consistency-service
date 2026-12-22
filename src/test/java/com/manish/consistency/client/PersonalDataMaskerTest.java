package com.manish.consistency.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.manish.consistency.client.PersonalDataMasker.Kind;
import com.manish.consistency.client.PersonalDataMasker.Masking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PersonalDataMaskerTest {

	@Test
	void masksEmails() {
		Masking masking = PersonalDataMasker.mask("Contact jane.doe+hr@example.co.uk for details.");

		assertThat(masking.texts().get(0)).isEqualTo("Contact [EMAIL_1] for details.");
		assertThat(masking.count(Kind.EMAIL)).isEqualTo(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "020 7946 0958", "02079460958", "+44 20 7946 0958", "+44 (0)20 7946 0958",
			"+442079460958", "07700 900123", "07700-900-123", "(020) 7946 0958", "0161 496 0000", "01632 960123" })
	void masksUkPhoneNumbers(String phone) {
		Masking masking = PersonalDataMasker.mask("Call " + phone + " today.");

		assertThat(masking.texts().get(0)).isEqualTo("Call [PHONE_1] today.");
		assertThat(masking.count(Kind.PHONE)).isEqualTo(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "AB 12 34 56 C", "AB123456C" })
	void masksNationalInsuranceNumbers(String nino) {
		Masking masking = PersonalDataMasker.mask("NI number: " + nino + ".");

		assertThat(masking.texts().get(0)).isEqualTo("NI number: [NINO_1].");
		assertThat(masking.count(Kind.NINO)).isEqualTo(1);
	}

	/** QQ123456C is HMRC's example format; the QQ prefix is never issued, so it is not masked. */
	@ParameterizedTest
	@ValueSource(strings = { "GB123456A", "QQ123456C", "AD123456C", "AB123456E", "ab123456c" })
	void leavesInvalidNationalInsuranceNumbers(String text) {
		assertThat(PersonalDataMasker.mask(text).texts().get(0)).isEqualTo(text);
	}

	@ParameterizedTest
	@ValueSource(strings = { "£1,250,000", "12.5%", "0.0123456789", "2025-26", "01/04/2026", "2026-03-31",
			"INC-2025-014", "1234 5678 9012", "20,000,000", "Rev 7", "v4.2", "0800", "04123456789", "06123456789",
			"0123 4567 8901 2345", "ISO 9001:2015", "SKU-0207946095", "1.0207946095" })
	void leavesOrdinaryNumbersAlone(String text) {
		Masking masking = PersonalDataMasker.mask("Value " + text + " here.");

		assertThat(masking.texts().get(0)).isEqualTo("Value " + text + " here.");
		assertThat(masking.total()).isZero();
	}

	@Test
	void keepsAPhoneNumberFollowedByAnotherNumber() {
		Masking masking = PersonalDataMasker.mask("Call 020 7946 0958 2 times.");

		assertThat(masking.texts().get(0)).isEqualTo("Call [PHONE_1] 2 times.");
	}

	@Test
	void sameValueGetsSamePlaceholderAcrossTexts() {
		Masking masking = PersonalDataMasker.mask("From a@example.com",
				"Reply to a@example.com or b@example.com; phone 020 7946 0958 or 020 7946 0958.");

		assertThat(masking.texts().get(0)).isEqualTo("From [EMAIL_1]");
		assertThat(masking.texts().get(1))
				.isEqualTo("Reply to [EMAIL_1] or [EMAIL_2]; phone [PHONE_1] or [PHONE_1].");
		assertThat(masking.count(Kind.EMAIL)).isEqualTo(2);
		assertThat(masking.count(Kind.PHONE)).isEqualTo(1);
	}

	@Test
	void restoresTheRealValues() {
		String original = "Jane (jane@example.com, 07700 900123, AB 12 34 56 C) and Joe (joe@example.com).";
		Masking masking = PersonalDataMasker.mask(original);

		assertThat(masking.texts().get(0)).doesNotContain("@", "07700", "AB 12");
		assertThat(masking.restore(masking.texts().get(0))).isEqualTo(original);
		assertThat(masking.restore("{\"who\":\"[EMAIL_2]\",\"tel\":\"[PHONE_1]\"}"))
				.isEqualTo("{\"who\":\"joe@example.com\",\"tel\":\"07700 900123\"}");
	}

	@Test
	void toStringShowsCountsOnly() {
		Masking masking = PersonalDataMasker.mask("jane@example.com");

		assertThat(masking.toString()).doesNotContain("jane").contains("EMAIL=1");
	}
}
