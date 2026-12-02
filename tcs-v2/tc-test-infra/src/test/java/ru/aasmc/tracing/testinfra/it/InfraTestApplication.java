package ru.aasmc.tracing.testinfra.it;

import java.time.Clock;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Минимальное приложение для тестов самой тестовой инфраструктуры. В его classpath есть JDBC, Kafka и
 * Web MVC, как у сервисов, и одна точка, читающая бин {@code Clock}.
 */
@SpringBootApplication
public class InfraTestApplication {

    @RestController
    static class ClockController {

        private final Clock clock;

        ClockController(Clock clock) {
            this.clock = clock;
        }

        @GetMapping("/test/clock")
        String now() {
            return clock.instant().toString();
        }
    }
}
