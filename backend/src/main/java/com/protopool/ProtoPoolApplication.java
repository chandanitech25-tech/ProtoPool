package com.protopool;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.time.ZoneId;

/**
 * Entry point for the ProtoPool Modular Monolith backend.
 */
@SpringBootApplication
@EnableScheduling
public class ProtoPoolApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProtoPoolApplication.class, args);
    }

    @Bean
    public Clock bookingClock(
            @Value("${protopool.booking.timezone:Asia/Kolkata}") String timezoneId
    ) {
        return Clock.system(ZoneId.of(timezoneId));
    }
}
