package com.protopool.auth.service;

import com.protopool.common.exception.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory brute-force protection for authentication attempts.
 * Locks repeated failed attempts for a configured cooldown window.
 */
@Service
public class LoginAttemptService {

    private final int maxFailedAttempts;
    private final Duration lockDuration;
    private final Map<String, AttemptState> attempts = new ConcurrentHashMap<>();

    public LoginAttemptService(
            @Value("${protopool.security.rate-limit.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${protopool.security.rate-limit.lock-duration-minutes:15}") long lockDurationMinutes
    ) {
        this.maxFailedAttempts = maxFailedAttempts;
        this.lockDuration = Duration.ofMinutes(lockDurationMinutes);
    }

    public void checkNotLocked(String key) {
        AttemptState state = attempts.get(key);
        if (state == null || state.lockedUntil() == null) {
            return;
        }
        Instant now = Instant.now();
        if (now.isBefore(state.lockedUntil())) {
            long secondsLeft = Math.max(1, Duration.between(now, state.lockedUntil()).toSeconds());
            throw new TooManyRequestsException(
                    "Too many failed login attempts. Try again in " + secondsLeft + " seconds."
            );
        }
        attempts.remove(key);
    }

    public void recordFailure(String key) {
        attempts.compute(key, (k, existing) -> {
            int nextCount = (existing == null ? 0 : existing.failedCount()) + 1;
            Instant lockedUntil = nextCount >= maxFailedAttempts
                    ? Instant.now().plus(lockDuration)
                    : null;
            return new AttemptState(nextCount, lockedUntil);
        });
    }

    public void recordSuccess(String key) {
        attempts.remove(key);
    }

    public int getRemainingAttempts(String key) {
        AttemptState state = attempts.get(key);
        if (state == null) {
            return maxFailedAttempts;
        }
        return Math.max(0, maxFailedAttempts - state.failedCount());
    }

    private record AttemptState(int failedCount, Instant lockedUntil) {
    }
}
