package com.manish.consistency.service.text;

import java.io.InputStream;
import java.util.List;

import com.manish.consistency.exception.DocumentExtractionException;
import com.manish.consistency.model.document.FileFormat;

/**
 * Extracts a document's text as chunks, each with a precise location, in document order.
 */
public interface DocumentTextExtractor {

	/** The format this extractor reads. */
	FileFormat format();

	/**
	 * Reads the content (without closing the stream) and returns its chunks in document order. Returns an empty
	 * list if the document has no text.
	 *
	 * @throws DocumentExtractionException if the file is encrypted, corrupt or otherwise unreadable
	 */
	List<ExtractedChunk> extract(InputStream content);
}
