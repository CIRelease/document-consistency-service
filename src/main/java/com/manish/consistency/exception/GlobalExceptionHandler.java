package com.manish.consistency.exception;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps exceptions to RFC 9457 {@link ProblemDetail} responses.
 * <p>
 * The base class already covers standard Spring MVC errors, including request validation (400), unsupported
 * content type (415) and upload size limits (413). This advice is deliberately not limited to particular
 * controllers, because multipart size limits are hit before any handler has been chosen.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(ResourceNotFoundException.class)
	public ProblemDetail handleNotFound(ResourceNotFoundException ex) {
		return problem(HttpStatus.NOT_FOUND, "Not found", ex.getMessage());
	}

	@ExceptionHandler(InvalidStateException.class)
	public ProblemDetail handleInvalidState(InvalidStateException ex) {
		return problem(HttpStatus.CONFLICT, "Invalid state", ex.getMessage());
	}

	/** A concurrent change to the same row (version check) or a lock that could not be taken in time. */
	@ExceptionHandler({ OptimisticLockingFailureException.class, PessimisticLockingFailureException.class })
	public ProblemDetail handleConcurrentChange(RuntimeException ex) {
		log.warn("Concurrent change rejected: {}", ex.getClass().getSimpleName());
		return problem(HttpStatus.CONFLICT, "Changed concurrently",
				"Someone else changed this at the same time. Reload and try again.");
	}

	@ExceptionHandler(DuplicateDocumentException.class)
	public ProblemDetail handleDuplicateDocument(DuplicateDocumentException ex) {
		ProblemDetail problem = problem(HttpStatus.CONFLICT, "Duplicate document", ex.getMessage());
		if (ex.getExistingDocumentId() != null) {
			problem.setProperty("existingDocumentId", ex.getExistingDocumentId());
		}
		return problem;
	}

	@ExceptionHandler(InvalidRequestException.class)
	public ProblemDetail handleInvalidRequest(InvalidRequestException ex) {
		return problem(HttpStatus.BAD_REQUEST, "Invalid request", ex.getMessage());
	}

	@ExceptionHandler(UnsupportedFileTypeException.class)
	public ProblemDetail handleUnsupportedFileType(UnsupportedFileTypeException ex) {
		return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported file type", ex.getMessage());
	}

	@ExceptionHandler(StorageException.class)
	public ProblemDetail handleStorage(StorageException ex, HttpServletRequest request) {
		log.error("File storage failed for {} {}, responding 500", request.getMethod(), request.getRequestURI(), ex);
		return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Storage error",
				"The file could not be stored. Please try again.");
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ProblemDetail handleConstraintViolation(ConstraintViolationException ex) {
		ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "Validation failed", "The request is not valid.");
		List<Map<String, String>> errors = ex.getConstraintViolations().stream()
				.map(v -> Map.of("field", v.getPropertyPath().toString(), "message", v.getMessage()))
				.toList();
		problem.setProperty("errors", errors);
		return problem;
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ProblemDetail problem = ex.getBody();
		problem.setTitle("Validation failed");
		problem.setDetail("The request is not valid.");
		List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
				.map(e -> Map.of("field", e.getField(), "message", String.valueOf(e.getDefaultMessage())))
				.toList();
		problem.setProperty("errors", errors);
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ProblemDetail problem = ex.getBody();
		problem.setTitle("File too large");
		problem.setDetail("The uploaded file is larger than the maximum allowed size.");
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	private static ProblemDetail problem(HttpStatus status, String title, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setTitle(title);
		return problem;
	}
}
