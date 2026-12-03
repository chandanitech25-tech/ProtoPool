package com.protopool.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

// Opt-in post-package test. Creates two identifiable smoke accounts and retains their rows.
class MysqlPersistenceIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ME = "/api/v1/users/me";
    private static final String HISTORY = ME + "/verification-requests";

    @Test
    void profilesAndRequestsSurvivePackagedServerRestart() throws Exception {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?/protopool(\\?.*)?"),
                "Set DB_URL to the dedicated local protopool database");
        assertEquals("protopool_app", System.getenv("DB_USERNAME"));
        assertFalse(System.getenv().getOrDefault("DB_PASSWORD", "").isBlank(), "Set DB_PASSWORD privately");
        assertTrue(System.getenv().getOrDefault("JWT_SECRET", "").getBytes(StandardCharsets.UTF_8).length >= 32,
                "Set a stable JWT_SECRET of at least 32 bytes");

        String suffix = UUID.randomUUID().toString();
        String studentEmail = "smoke-student-" + suffix + "@example.test";
        String ownerEmail = "smoke-owner-" + suffix + "@example.test";
        String password = UUID.randomUUID().toString();
        try (Connection db = DriverManager.getConnection(url, "protopool_app", System.getenv("DB_PASSWORD"))) {
            try (var s = db.createStatement(); var rows = s.executeQuery("SELECT DATABASE(), CURRENT_USER()")) {
                assertTrue(rows.next());
                assertEquals("protopool", rows.getString(1));
                assertEquals("protopool_app@localhost", rows.getString(2));
            }
            try (var s = db.createStatement(); var rows = s.executeQuery(Files.readString(Path.of("../database/check-schema.sql")))) {
                assertFalse(rows.next(), "MySQL keys, indexes or table settings differ from the Phase 2 baseline");
            }
            try (var server = new Server()) {
                Client student = new Client(server.origin);
                assertEquals("MySQL", student.call("GET", "/api/v1/health", null, 200).at("/database/engine").asText());
                student.register(studentEmail, password, "STUDENT");
                student.call("PUT", ME, Map.of("fullName", "Updated Smoke Student"), 200);
                Client owner = new Client(server.origin);
                owner.register(ownerEmail, password, "OWNER");
                owner.call("POST", HISTORY, Map.of("organizationName", "Smoke Lab", "justificationNotes", "I maintain lab equipment."), 201);
                checkRows(db, studentEmail, ownerEmail);
            }
            try (var restarted = new Server()) {
                Client student = new Client(restarted.origin);
                assertEquals("MySQL", student.call("GET", "/api/v1/health", null, 200).at("/database/engine").asText());
                student.call("GET", ME, null, 401);
                student.login(studentEmail, password);
                assertEquals("Updated Smoke Student", student.call("GET", ME, null, 200).get("fullName").asText());
                student.call("GET", "/api/v1/admin/verification-requests", null, 403);
                Client owner = new Client(restarted.origin);
                owner.login(ownerEmail, password);
                assertEquals("PENDING", owner.call("GET", HISTORY, null, 200).at("/0/status").asText());
                checkRows(db, studentEmail, ownerEmail);
            }
        }
    }

    private static void checkRows(Connection db, String student, String owner) throws Exception {
        try (var query = db.prepareStatement("SELECT full_name FROM users WHERE email = ?")) {
            query.setString(1, student);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("Updated Smoke Student", rows.getString(1));
            }
        }
        try (var query = db.prepareStatement("""
                SELECT r.status FROM verification_requests r JOIN users u ON u.id = r.user_id
                WHERE u.email = ? AND r.organization_name = 'Smoke Lab'
                """)) {
            query.setString(1, owner);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("PENDING", rows.getString(1));
            }
        }
    }

    private static class Server implements AutoCloseable {
        private final Process child;
        private final String origin;

        Server() throws Exception {
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-jar", System.getProperty("smoke.jar"), "--spring.profiles.active=mysql",
                    "--server.address=127.0.0.1", "--server.port=0", "--spring.jpa.hibernate.ddl-auto=validate");
            // Keep private runtime values out of command arguments and activate only the intended DB settings.
            builder.environment().clear();
            for (String key : new String[]{"DB_URL", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET"}) {
                builder.environment().put(key, System.getenv(key));
            }
            child = builder.redirectErrorStream(true).start();
            var ready = new CompletableFuture<String>();
            Thread.startVirtualThread(() -> {
                var pattern = Pattern.compile("Tomcat started on port (\\d+)");
                try (var reader = child.inputReader()) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        var match = pattern.matcher(line);
                        if (match.find()) ready.complete("http://127.0.0.1:" + match.group(1));
                    }
                    ready.completeExceptionally(new IOException("MySQL application stopped during startup"));
                } catch (IOException ex) {
                    ready.completeExceptionally(ex);
                }
            });
            try {
                origin = ready.get(45, TimeUnit.SECONDS);
            } catch (Exception ex) {
                close();
                throw ex;
            }
        }

        public void close() throws InterruptedException {
            child.destroy();
            if (!child.waitFor(10, TimeUnit.SECONDS)) child.destroyForcibly().waitFor();
        }
    }

    private static class Client {
        private final String origin;
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        Client(String origin) { this.origin = origin; }

        void register(String email, String password, String role) throws Exception {
            call("POST", "/api/v1/auth/register", Map.of("email", email, "password", password,
                    "fullName", "Smoke User", "role", role), 201);
        }

        void login(String email, String password) throws Exception {
            call("POST", "/api/v1/auth/login", Map.of("email", email, "password", password), 200);
        }

        JsonNode call(String method, String path, Map<String,String> data, int status) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(10));
            if (data != null) {
                if (cookies.getCookieStore().getCookies().stream().noneMatch(c -> c.getName().equals("XSRF-TOKEN"))) {
                    call("GET", "/api/v1/auth/csrf", null, 200);
                }
                var csrf = cookies.getCookieStore().getCookies().stream()
                        .filter(cookie -> cookie.getName().equals("XSRF-TOKEN")).findFirst().orElseThrow();
                request.header("X-XSRF-TOKEN", URLDecoder.decode(csrf.getValue(), StandardCharsets.UTF_8));
                request.header("Content-Type", "application/json").method(method,
                        HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(data)));
            }
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(status, response.statusCode(), method + " " + path);
            return JSON.readTree(response.body()).path("data");
        }
    }
}
