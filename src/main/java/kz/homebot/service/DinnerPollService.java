package kz.homebot.service;

import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class DinnerPollService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Almaty");
    private final JdbcTemplate jdbc;
    private final HouseholdSettingsService settings;

    public DinnerPollService(JdbcTemplate jdbc, HouseholdSettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    @Transactional
    public Start start(Member member, long chat, Instant now) {
        long household = member.getHousehold().getId();
        if (jdbc.queryForList("""
                SELECT h.id FROM household h WHERE h.id = ? AND h.telegram_chat_id = ?
                AND EXISTS (SELECT 1 FROM member m WHERE m.household_id = h.id AND m.id = ? AND m.telegram_user_id = ?)
                FOR UPDATE
                """, Long.class, household, chat, member.getId(), member.getTelegramUserId()).isEmpty()) {
            return new Start(StartStatus.DENIED, null);
        }
        LocalDate date = now.atZone(ZONE).toLocalDate();
        Instant expiry = date.atTime(settings.forHousehold(household).dinnerTime()).atZone(ZONE).toInstant();
        if (!now.isBefore(expiry)) return new Start(StartStatus.ENDED, null);
        var existing = jdbc.query("""
                SELECT status, expires_at FROM dinner_poll WHERE household_id = ? AND poll_date = ?
                """, (rs, n) -> {
                    if (!now.isBefore(UtcTimestamp.instant(rs.getObject("expires_at", LocalDateTime.class)))) {
                        return StartStatus.ENDED;
                    }
                    return "FAILED".equals(rs.getString("status")) ? StartStatus.FAILED : StartStatus.EXISTS;
                }, household, date).stream().findFirst();
        if (existing.isPresent()) return new Start(existing.orElseThrow(), null);
        String token = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO dinner_poll(id, household_id, poll_date, expires_at, status)
                VALUES (?, ?, ?, ?, 'OPEN')
                """, token, household, date, UtcTimestamp.from(expiry));
        return new Start(StartStatus.CREATED, token);
    }

    public void announced(String token, Integer messageId) {
        jdbc.update("""
                UPDATE dinner_poll SET message_id = ?, status = ?
                WHERE id = ? AND status = 'OPEN' AND message_id IS NULL
                """, messageId, messageId == null ? "FAILED" : "OPEN", token);
    }

    @Transactional
    public Optional<Tally> vote(Member member, long chat, int messageId, String token, Choice choice, Instant now) {
        long household = member.getHousehold().getId();
        var poll = jdbc.query("""
                SELECT p.status, p.expires_at FROM dinner_poll p
                WHERE p.id = ? AND p.household_id = ? AND p.message_id = ?
                AND EXISTS (SELECT 1 FROM member m JOIN household h ON h.id = m.household_id
                            WHERE m.household_id = p.household_id AND h.telegram_chat_id = ?
                            AND m.id = ? AND m.telegram_user_id = ?)
                FOR UPDATE
                """, (rs, n) -> new PollState(rs.getString("status"),
                UtcTimestamp.instant(rs.getObject("expires_at", LocalDateTime.class))),
                token, household, messageId, chat, member.getId(), member.getTelegramUserId()).stream().findFirst();
        if (poll.isEmpty()) return Optional.empty();
        var state = poll.orElseThrow();
        boolean ended = !"OPEN".equals(state.status()) || !now.isBefore(state.expiresAt());
        if (ended) {
            jdbc.update("UPDATE dinner_poll SET status = 'EXPIRED' WHERE id = ? AND status = 'OPEN'", token);
        } else {
            var updated = UtcTimestamp.from(now);
            int changed = jdbc.update("""
                    UPDATE dinner_response SET choice = ?, updated_at = ? WHERE poll_id = ? AND member_id = ?
                    """, choice.name(), updated, token, member.getId());
            if (changed == 0) {
                jdbc.update("INSERT INTO dinner_response(poll_id, member_id, choice, updated_at) VALUES (?, ?, ?, ?)",
                        token, member.getId(), choice.name(), updated);
            }
        }
        var counts = new EnumMap<Choice, Integer>(Choice.class);
        jdbc.query("SELECT choice, count(*) AS total FROM dinner_response WHERE poll_id = ? GROUP BY choice",
                rs -> { counts.put(Choice.valueOf(rs.getString("choice")), rs.getInt("total")); }, token);
        return Optional.of(new Tally(ended, Map.copyOf(counts)));
    }

    public enum StartStatus { CREATED, EXISTS, ENDED, FAILED, DENIED }
    public enum Choice { YES, NO, UNSURE }
    public record Start(StartStatus status, String token) {}
    public record Tally(boolean ended, Map<Choice, Integer> counts) {}
    private record PollState(String status, Instant expiresAt) {}
}
