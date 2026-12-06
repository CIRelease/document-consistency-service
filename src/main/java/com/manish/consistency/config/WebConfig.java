package com.manish.consistency.config;

import com.manish.consistency.controller.web.AnalystInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Spring MVC set-up for the HTML pages.
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

	private final AnalystInterceptor analystInterceptor;

	public WebConfig(AnalystInterceptor analystInterceptor) {
		this.analystInterceptor = analystInterceptor;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(analystInterceptor)
				.addPathPatterns("/**")
				.excludePathPatterns("/analyst", "/css/**", "/js/**", "/api/**", "/swagger-ui/**", "/swagger-ui.html",
						"/v3/**", "/actuator/**", "/error", "/favicon.ico");
	}
}
