package com.example.Petbulance_BE.global.config.clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 서비스 전체가 공유하는 시계.
 *
 * <p>"지금 영업 중인가", "오늘 날짜 키" 같은 비즈니스 시각은 JVM 기본 타임존(-Duser.timezone)에
 * 기대지 않고 항상 한국 시간으로 계산한다. 테스트에서는 {@link Clock#fixed}로 바꿔 끼운다.
 */
@Configuration
public class ClockConfig {

    public static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    @Bean
    public Clock clock() {
        return Clock.system(SERVICE_ZONE);
    }
}
