package com.manish.consistency.service.storage;

/**
 * The result of storing an uploaded file.
 *
 * @param storageKey key to pass to {@link DocumentStorage#open(String)}
 * @param sha256     lower-case hex SHA-256 of the content
 * @param sizeBytes  number of bytes stored
 */
public record StoredFile(String storageKey, String sha256, long sizeBytes) {
}
