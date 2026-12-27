package com.jevra.server;

import com.jevra.server.sample.SampleDataLoader;
import java.io.IOException;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class JevraServerApplication {

	public static void main(String[] args) throws IOException, InterruptedException {
		var context = SpringApplication.run(JevraServerApplication.class, args);
		var sample = context.getBeanProvider(SampleDataLoader.class).getIfAvailable();
		if (sample != null) {
			// 표준 seed와 미완료 작업 복구가 끝난 뒤 일회성 배치를 시작한다.
			try (context) {
				sample.load();
			}
		}
	}

}
