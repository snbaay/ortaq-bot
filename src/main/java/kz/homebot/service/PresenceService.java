package kz.homebot.service;

import kz.homebot.domain.Member;
import kz.homebot.domain.PresenceStatus;
import kz.homebot.domain.PresenceStatus.State;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class PresenceService {
    private static final Duration LIFETIME = Duration.ofHours(12);
    private final JdbcTemplate jdbc;

    public PresenceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public boolean set(Member actor, long chat, State state, Instant now) {
        if (!lockMember(actor, chat)) return false;
        long household = actor.getHousehold().getId();
        var updated = UtcTimestamp.from(now);
        var expires = UtcTimestamp.from(now.plus(LIFETIME));
        int changed = jdbc.update("""
                UPDATE presence_status SET status = ?, expires_at = ?, updated_at = ?
                WHERE household_id = ? AND member_id = ?
                """, state.name(), expires, updated, household, actor.getId());
        if (changed == 0) {
            jdbc.update("""
                    INSERT INTO presence_status(household_id, member_id, status, expires_at, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, household, actor.getId(), state.name(), expires, updated);
        }
        return true;
    }

    @Transactional
    public boolean clear(Member actor, long chat) {
        if (!lockMember(actor, chat)) return false;
        jdbc.update("DELETE FROM presence_status WHERE household_id = ? AND member_id = ?",
                actor.getHousehold().getId(), actor.getId());
        return true;
    }

    @Transactional(readOnly = true)
    public List<PresenceStatus> active(Member viewer, long chat, Instant now) {
        return jdbc.query("""
                SELECT p.member_id, m.display_name, p.status, p.expires_at FROM presence_status p
                JOIN household h ON h.id = p.household_id AND h.telegram_chat_id = ?
                JOIN member viewer ON viewer.household_id = h.id AND viewer.id = ? AND viewer.telegram_user_id = ?
                JOIN member m ON m.id = p.member_id AND m.household_id = h.id
                WHERE p.household_id = ? AND p.expires_at > ?
                ORDER BY m.display_name, m.id
                """, (rs, n) -> new PresenceStatus(rs.getLong("member_id"), rs.getString("display_name"),
                State.valueOf(rs.getString("status")), UtcTimestamp.instant(rs.getObject("expires_at", LocalDateTime.class))),
                chat, viewer.getId(), viewer.getTelegramUserId(), viewer.getHousehold().getId(), UtcTimestamp.from(now));
    }

    private boolean lockMember(Member actor, long chat) {
        return !jdbc.queryForList("""
                SELECT id FROM member WHERE id = ? AND telegram_user_id = ?
                AND household_id = (SELECT id FROM household WHERE id = ? AND telegram_chat_id = ?)
                FOR UPDATE
                """, Long.class, actor.getId(), actor.getTelegramUserId(), actor.getHousehold().getId(), chat).isEmpty();
    }

    @Scheduled(cron = "${bot.presence.cleanup-cron:0 * * * * *}")
    public void removeExpired() {
        removeExpired(Instant.now());
    }

    public int removeExpired(Instant now) {
        return jdbc.update("DELETE FROM presence_status WHERE expires_at <= ?", UtcTimestamp.from(now));
    }
}
