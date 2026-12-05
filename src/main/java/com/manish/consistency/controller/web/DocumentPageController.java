package com.manish.consistency.controller.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the Documents page.
 */
@Controller
public class DocumentPageController {

	@GetMapping("/")
	public String documents() {
		return "documents";
	}
}
