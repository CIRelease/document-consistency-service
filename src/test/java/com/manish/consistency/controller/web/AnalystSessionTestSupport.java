package com.manish.consistency.controller.web;

import org.springframework.mock.web.MockHttpSession;

/**
 * Test helper: a session in which the analyst has already given their name.
 */
public final class AnalystSessionTestSupport {

	private AnalystSessionTestSupport() {
	}

	public static MockHttpSession signedIn(String name) {
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(AnalystSession.ATTRIBUTE, name);
		return session;
	}
}
