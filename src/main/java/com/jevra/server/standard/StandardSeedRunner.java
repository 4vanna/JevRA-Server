package com.jevra.server.standard;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 서버 기동 시 {@code standard.yml} 초기 Seed를 멱등 적재한다.
 * {@code jevra.standard.seed-enabled=false}로 비활성화할 수 있다.
 */
@Component
@ConditionalOnProperty(prefix = "jevra.standard", name = "seed-enabled", havingValue = "true", matchIfMissing = true)
public class StandardSeedRunner implements ApplicationRunner {

    private final StandardSeedLoader seedLoader;

    public StandardSeedRunner(StandardSeedLoader seedLoader) {
        this.seedLoader = seedLoader;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedLoader.loadConfiguredSeed();
    }
}
