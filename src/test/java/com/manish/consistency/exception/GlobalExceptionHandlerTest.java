package com.manish.consistency.exception;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

class GlobalExceptionHandlerTest {

	private final MockMvcTester mvc = MockMvcTester.create(MockMvcBuilders
			.standaloneSetup(new ThrowingController())
			.setControllerAdvice(new GlobalExceptionHandler())
			.build());

	@Test
	void notFoundIs404ProblemDetail() {
		assertThat(mvc.get().uri("/not-found"))
				.hasStatus(404)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Not found"))
				.hasPathSatisfying("$.detail", v -> v.assertThat().isEqualTo("Document 42 was not found."));
	}

	@Test
	void invalidStateIs409ProblemDetail() {
		assertThat(mvc.get().uri("/invalid-state"))
				.hasStatus(409)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Invalid state"));
	}

	@Test
	void unsupportedFileTypeIs415ProblemDetail() {
		assertThat(mvc.get().uri("/unsupported-file"))
				.hasStatus(415)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Unsupported file type"));
	}

	@Test
	void unsupportedContentTypeIs415ProblemDetail() {
		assertThat(mvc.post().uri("/validated").contentType(MediaType.TEXT_PLAIN).content("hello"))
				.hasStatus(415)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
	}

	@Test
	void uploadTooLargeIs413ProblemDetail() {
		assertThat(mvc.get().uri("/too-large"))
				.hasStatus(413)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("File too large"));
	}

	@Test
	void validationErrorIs400WithFieldErrors() {
		assertThat(mvc.post().uri("/validated").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
				.hasStatus(400)
				.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
				.bodyJson()
				.hasPathSatisfying("$.title", v -> v.assertThat().isEqualTo("Validation failed"))
				.hasPathSatisfying("$.errors[0].field", v -> v.assertThat().isEqualTo("name"));
	}

	record NameRequest(@NotBlank String name) {
	}

	@RestController
	static class ThrowingController {

		@GetMapping("/not-found")
		void notFound() {
			throw new ResourceNotFoundException("Document 42 was not found.");
		}

		@GetMapping("/invalid-state")
		void invalidState() {
			throw new InvalidStateException("The document has already been accepted.");
		}

		@GetMapping("/unsupported-file")
		void unsupportedFile() {
			throw new UnsupportedFileTypeException("Only PDF, DOCX and XLSX files are supported.");
		}

		@GetMapping("/too-large")
		void tooLarge() {
			throw new MaxUploadSizeExceededException(50L * 1024 * 1024);
		}

		@PostMapping("/validated")
		void validated(@Valid @RequestBody NameRequest request) {
		}
	}
}
