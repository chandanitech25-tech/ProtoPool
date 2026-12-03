package com.protopool;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ProtoPoolApplicationTests {

    @Test
    void contextLoads() {
        // Verifies Spring Boot application context, JPA, and SecurityConfig initialize cleanly.
    }
}
