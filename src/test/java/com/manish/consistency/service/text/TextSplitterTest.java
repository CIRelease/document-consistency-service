package com.manish.consistency.service.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class TextSplitterTest {

	@Test
	void shortTextIsOnePart() {
		assertThat(TextSplitter.split("One sentence. Two sentences.")).containsExactly("One sentence. Two sentences.");
	}

	@Test
	void blankTextHasNoParts() {
		assertThat(TextSplitter.split("  ")).isEmpty();
		assertThat(TextSplitter.split(null)).isEmpty();
	}

	@Test
	void longTextSplitsAtSentenceEndsWithinLimit() {
		String sentence = "This sentence is exactly fifty characters long ok. ";
		String text = sentence.repeat(10).strip();

		List<String> parts = TextSplitter.split(text, 120);

		assertThat(parts).hasSizeGreaterThan(1).allSatisfy(part -> {
			assertThat(part.length()).isLessThanOrEqualTo(120);
			assertThat(part).endsWith(".");
		});
		assertThat(String.join(" ", parts)).isEqualTo(text);
	}

	@Test
	void overlongSentenceSplitsAtWhitespace() {
		String text = "word ".repeat(100).strip();

		List<String> parts = TextSplitter.split(text, 42);

		assertThat(parts).allSatisfy(part -> {
			assertThat(part.length()).isLessThanOrEqualTo(42);
			assertThat(part).doesNotStartWith(" ").doesNotEndWith(" ").doesNotContain("wor d");
		});
		assertThat(String.join(" ", parts)).isEqualTo(text);
	}

	@Test
	void textWithoutWhitespaceIsHardCut() {
		String text = "x".repeat(100);

		assertThat(TextSplitter.split(text, 30)).containsExactly("x".repeat(30), "x".repeat(30), "x".repeat(30),
				"x".repeat(10));
	}

	@Test
	void normaliseCleansWhitespaceAndControlCharacters() {
		String raw = "  Line\tone  \r\nLine\u0000 two\r\n\r\n\r\n\r\nLine three  ";

		assertThat(TextSplitter.normalise(raw)).isEqualTo("Line one\nLine two\n\nLine three");
	}
}
