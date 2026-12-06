package com.manish.consistency.service.storage;

import java.io.InputStream;

/**
 * Stores original uploaded files and reads them back. Implementations must never derive paths from
 * user-supplied names.
 */
public interface DocumentStorage {

	/** Stores the stream's content and returns its key, hash and size. Does not close the stream. */
	StoredFile store(InputStream content);

	/** Opens a stored file. The caller must close the stream. */
	InputStream open(String storageKey);
}
