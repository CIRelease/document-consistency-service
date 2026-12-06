package com.manish.consistency.controller.web;

import com.manish.consistency.exception.InvalidRequestException;
import com.manish.consistency.service.workspace.AnalystNames;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The form where an analyst says who they are. This identifies, it does not authenticate.
 */
@Controller
public class AnalystPageController {

	@GetMapping("/analyst")
	public String form(@RequestParam(name = "next", required = false) String next, HttpServletRequest request,
			Model model) {
		model.addAttribute("name", AnalystSession.get(request));
		model.addAttribute("next", safeNext(next));
		return "analyst";
	}

	@PostMapping("/analyst")
	public String submit(@RequestParam(name = "name", required = false) String name,
			@RequestParam(name = "next", required = false) String next, HttpServletRequest request, Model model) {
		try {
			AnalystSession.set(request, AnalystNames.normalise(name));
		}
		catch (InvalidRequestException ex) {
			model.addAttribute("name", name);
			model.addAttribute("next", safeNext(next));
			model.addAttribute("errorMessage", ex.getMessage());
			return "analyst";
		}
		return "redirect:" + safeNext(next);
	}

	/**
	 * Returns {@code next} only if it is a plain local path, otherwise "/", to avoid open redirects.
	 * Backslashes, whitespace and control characters are refused because browsers strip or reinterpret them
	 * (for example "/\t/evil.com" becomes "//evil.com").
	 */
	static String safeNext(String next) {
		if (next == null || !next.startsWith("/") || next.startsWith("//") || next.startsWith("/analyst")) {
			return "/";
		}
		for (int i = 0; i < next.length(); i++) {
			char c = next.charAt(i);
			if (c == '\\' || c < 0x20 || c == 0x7F || Character.isWhitespace(c) || Character.isSpaceChar(c)) {
				return "/";
			}
		}
		return next;
	}
}
