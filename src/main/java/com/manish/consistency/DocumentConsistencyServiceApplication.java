package com.manish.consistency;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DocumentConsistencyServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(DocumentConsistencyServiceApplication.class, args);
	}

}
