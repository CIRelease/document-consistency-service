package com.manish.consistency.controller.web;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sends page requests to the name form when the analyst has not yet said who they are.
 * GET requests come back to where they started; other requests return to the Documents page.
 */
@Component
public class AnalystInterceptor implements HandlerInterceptor {

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
			throws IOException {
		if (AnalystSession.get(request) != null) {
			return true;
		}
		String target = "/analyst";
		if (HttpMethod.GET.matches(request.getMethod())) {
			String next = request.getRequestURI().substring(request.getContextPath().length());
			if (request.getQueryString() != null) {
				next += "?" + request.getQueryString();
			}
			// Template variable, so '&' and '=' inside next are encoded as data rather than read as separators.
			target = UriComponentsBuilder.fromPath("/analyst").queryParam("next", "{next}")
					.encode().buildAndExpand(next).toUriString();
		}
		response.sendRedirect(request.getContextPath() + target);
		return false;
	}
}
