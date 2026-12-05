package com.manish.consistency.controller.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Adds the analyst's name to the model of every page, for the layout header.
 */
@ControllerAdvice(basePackageClasses = AnalystModelAdvice.class)
public class AnalystModelAdvice {

	@ModelAttribute("analystName")
	public String analystName(HttpServletRequest request) {
		return AnalystSession.get(request);
	}
}
