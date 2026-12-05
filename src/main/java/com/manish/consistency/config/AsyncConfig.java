package com.manish.consistency.config;

import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * The bounded executor for background text extraction.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class AsyncConfig {

	public static final String EXTRACTION_EXECUTOR = "extractionExecutor";

	@Bean(name = EXTRACTION_EXECUTOR)
	public TaskExecutor extractionExecutor(AppProperties properties) {
		AppProperties.Extraction settings = properties.extraction();
		if (!settings.async()) {
			return new SyncTaskExecutor();
		}
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(settings.threads());
		executor.setMaxPoolSize(settings.threads());
		executor.setQueueCapacity(settings.queueCapacity());
		executor.setThreadNamePrefix("extract-");
		// When the queue is full the uploading request runs the extraction itself. Rejecting instead would throw
		// inside the after-commit callback and fail a request whose upload has already been committed.
		executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(30);
		return executor;
	}
}
