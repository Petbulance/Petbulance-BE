package com.example.Petbulance_BE;

import com.example.Petbulance_BE.global.config.clock.ClockConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.redis.repository.configuration.EnableRedisRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

@EnableScheduling
@SpringBootApplication
@EnableJpaRepositories(basePackages = "com.example.Petbulance_BE.domain")
public class PetbulanceBeApplication {

	public static void main(String[] args) {
		// 엔티티 타임스탬프·@Scheduled 등 아직 Clock을 거치지 않는 코드가 -Duser.timezone 없이도 한국 시간을 쓰도록 고정한다.
		TimeZone.setDefault(TimeZone.getTimeZone(ClockConfig.SERVICE_ZONE));
		SpringApplication.run(PetbulanceBeApplication.class, args);
	}

}
