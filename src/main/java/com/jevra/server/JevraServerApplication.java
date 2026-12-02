package com.jevra.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class JevraServerApplication {

	public static void main(String[] args) {
		SpringApplication.run(JevraServerApplication.class, args);
	}

}
