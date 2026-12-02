package com.jevra.server.review;

import com.jevra.server.profile.ProfileAutoCompletionHandler;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * AI 정규화가 검토 대기 0건({@code AUTO_CONFIRMED} 100%)으로 완료된 파일에 대해
 * 확정 경력 테이블 투영과 커밋 후 #56 그래프 동기화 훅을 실행하는 어댑터 (#103, JEV-166).
 */
@Component
public class AutoConfirmedCareerHandler implements ProfileAutoCompletionHandler {

    private final ConfirmedCareerProjector careerProjector;
    private final ConfirmedCareerHook confirmedCareerHook;

    public AutoConfirmedCareerHandler(
            ConfirmedCareerProjector careerProjector,
            ConfirmedCareerHook confirmedCareerHook
    ) {
        this.careerProjector = careerProjector;
        this.confirmedCareerHook = confirmedCareerHook;
    }

    @Override
    public Optional<Runnable> onAutoCompletedInTx(String fileId) {
        return careerProjector.projectAndCompleteIfReady(fileId)
                .map(event -> () -> confirmedCareerHook.onCareerConfirmed(event));
    }
}
