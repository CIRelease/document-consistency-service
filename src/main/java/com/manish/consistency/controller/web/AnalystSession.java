package com.manish.consistency.controller.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Keeps the analyst's self-declared name in the HTTP session.
 */
public final class AnalystSession {

	static final String ATTRIBUTE = "analystName";

	private AnalystSession() {
	}

	/** The name in the current session, or {@code null}. Never creates a session. */
	public static String get(HttpServletRequest request) {
		HttpSession session = request.getSession(false);
		return session == null ? null : (String) session.getAttribute(ATTRIBUTE);
	}

	/** Stores an already validated name. */
	public static void set(HttpServletRequest request, String name) {
		request.getSession(true).setAttribute(ATTRIBUTE, name);
	}
}
