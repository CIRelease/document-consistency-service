package com.manish.consistency.controller.web;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import com.manish.consistency.config.AppProperties;
import org.springframework.stereotype.Component;

/**
 * Formatting helpers for templates, used as {@code ${@display.time(...)}}. Times are stored in UTC and shown in
 * the configured display time zone.
 */
@Component("display")
public class DisplayFormatter {

	private final DateTimeFormatter timeFormatter;

	public DisplayFormatter(AppProperties properties) {
		this.timeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.UK)
				.withZone(ZoneId.of(properties.web().displayTimeZone()));
	}

	/** For example "5 Dec 2026, 13:09"; empty for {@code null}. */
	public String time(Instant instant) {
		return instant == null ? "" : timeFormatter.format(instant);
	}

	/** The exact UTC instant, for tooltips; empty for {@code null}. */
	public String utc(Instant instant) {
		return instant == null ? "" : DateTimeFormatter.ISO_INSTANT.format(instant);
	}

	/** For example "512 B", "12.3 KB", "4.0 MB". */
	public String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(Locale.UK, "%.1f KB", bytes / 1024.0);
		}
		return String.format(Locale.UK, "%.1f MB", bytes / (1024.0 * 1024.0));
	}
}
