package com.manish.consistency.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata shown in Swagger UI.
 */
@Configuration
public class OpenApiConfig {

	@Bean
	public OpenAPI documentConsistencyOpenApi() {
		return new OpenAPI().info(new Info()
				.title("Document Consistency Service API")
				.version("v1")
				.description("Upload documents, review the contradictions found within them and against the "
						+ "repository's current facts, and resolve each conflict before a document is accepted."));
	}
}
