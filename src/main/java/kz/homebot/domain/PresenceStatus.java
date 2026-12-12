package kz.homebot.domain;

import java.time.Instant;

public record PresenceStatus(long memberId, String name, State state, Instant expiresAt) {
    public enum State { HOME, AWAY }
}
