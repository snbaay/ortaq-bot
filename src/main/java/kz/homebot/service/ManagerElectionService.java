package kz.homebot.service;

import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class ManagerElectionService {
    private static final String SELECT = """
            SELECT e.*, m.display_name AS candidate_name, h.telegram_chat_id,
                (SELECT count(*) FROM household_manager_vote v JOIN member voter ON v.member_id = voter.id
                    WHERE v.election_id = e.id AND voter.household_id = e.household_id) AS votes,
                (SELECT count(*) FROM member resident WHERE resident.household_id = e.household_id) AS members
            FROM household_manager_election e JOIN member m ON m.id = e.candidate_member_id
            JOIN household h ON h.id = e.household_id
            """;
    private static final RowMapper<Election> ROW = (rs, row) -> new Election(rs.getLong("id"), rs.getString("token"),
            rs.getLong("household_id"), rs.getLong("telegram_chat_id"), rs.getLong("candidate_member_id"),
            rs.getString("candidate_name"), rs.getInt("votes"), rs.getInt("members"),
            UtcTimestamp.instant(rs.getObject("expires_at", LocalDateTime.class)), rs.getBoolean("passed"),
            rs.getObject("message_id", Integer.class));

    private final JdbcTemplate jdbc;
    private final HouseholdSettingsService settings;

    public ManagerElectionService(JdbcTemplate jdbc, HouseholdSettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    @Transactional
    public Optional<Election> propose(Member proposer, long candidate) {
        long household = lockHousehold(proposer);
        if (settings.forHousehold(household).managerId() != null || !currentMember(household, candidate)) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        var active = jdbc.query(SELECT + " WHERE e.household_id = ? AND e.expires_at > ? AND NOT e.passed",
                ROW, household, UtcTimestamp.from(now)).stream().findFirst();
        if (active.isPresent()) {
            return active;
        }
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO household_manager_election(household_id, proposer_member_id, candidate_member_id,
                        token, expires_at, next_announcement_at) VALUES (?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            statement.setLong(1, household);
            statement.setLong(2, proposer.getId());
            statement.setLong(3, candidate);
            statement.setString(4, UUID.randomUUID().toString().replace("-", ""));
            statement.setObject(5, UtcTimestamp.from(now.plus(Duration.ofDays(1))));
            statement.setObject(6, UtcTimestamp.from(now));
            return statement;
        }, key);
        return byId(Objects.requireNonNull(key.getKey()).longValue());
    }

    @Transactional
    public Optional<Election> vote(Member voter, long chat, String token, int messageId) {
        long household = lockHousehold(voter);
        var found = jdbc.query(SELECT + """
                WHERE e.household_id = ? AND h.telegram_chat_id = ? AND e.token = ? AND e.message_id = ?
                """, ROW, household, chat, token, messageId).stream().findFirst();
        if (found.isEmpty() || found.get().passed() || !found.get().expiresAt().isAfter(Instant.now())) {
            return found;
        }
        var election = found.get();
        if (settings.forHousehold(household).managerId() != null || !currentMember(household, election.candidateId())) {
            return Optional.empty();
        }
        if (jdbc.queryForObject("SELECT count(*) FROM household_manager_vote WHERE election_id = ? AND member_id = ?",
                Integer.class, election.id(), voter.getId()) == 0) {
            jdbc.update("INSERT INTO household_manager_vote(election_id, member_id, voted_at) VALUES (?, ?, ?)",
                    election.id(), voter.getId(), UtcTimestamp.from(Instant.now()));
        }
        var tally = byId(election.id()).orElseThrow();
        if (tally.votes() >= tally.needed()) {
            int updated = jdbc.update("""
                    UPDATE household_settings SET manager_member_id = ?, version = version + 1
                    WHERE household_id = ? AND manager_member_id IS NULL
                    """, tally.candidateId(), household);
            if (updated == 0) {
                jdbc.update("INSERT INTO household_settings(household_id, manager_member_id) VALUES (?, ?)",
                        household, tally.candidateId());
            }
            jdbc.update("UPDATE household_manager_election SET passed = TRUE WHERE id = ?", tally.id());
            audit(household, null, tally.candidateId(), voter.getId(), tally.id());
            return byId(tally.id());
        }
        return Optional.of(tally);
    }

    @Transactional
    public boolean transfer(Member actor, long next, int expectedVersion) {
        long household = lockHousehold(actor);
        if (next == actor.getId() || !currentMember(household, next)) {
            return false;
        }
        int updated = jdbc.update("""
                UPDATE household_settings SET manager_member_id = ?, version = version + 1
                WHERE household_id = ? AND manager_member_id = ? AND version = ?
                """, next, household, actor.getId(), expectedVersion);
        if (updated == 1) {
            audit(household, actor.getId(), next, actor.getId(), null);
        }
        return updated == 1;
    }

    public boolean claim(long id) {
        Instant now = Instant.now();
        return jdbc.update("""
                UPDATE household_manager_election SET announcement_attempts = announcement_attempts + 1,
                    next_announcement_at = ? WHERE id = ? AND message_id IS NULL AND NOT passed AND expires_at > ?
                    AND announcement_attempts < 3 AND next_announcement_at <= ?
                """, UtcTimestamp.from(now.plusSeconds(60)), id, UtcTimestamp.from(now), UtcTimestamp.from(now)) == 1;
    }

    public void announced(long id, int message) {
        jdbc.update("UPDATE household_manager_election SET message_id = ? WHERE id = ? AND message_id IS NULL", message, id);
    }

    private Optional<Election> byId(long id) {
        return jdbc.query(SELECT + " WHERE e.id = ?", ROW, id).stream().findFirst();
    }

    private void audit(long household, Long previous, long next, long actor, Long election) {
        jdbc.update("""
                INSERT INTO household_manager_change(household_id, previous_manager_id, manager_member_id,
                    changed_by_member_id, election_id, changed_at) VALUES (?, ?, ?, ?, ?, ?)
                """, household, previous, next, actor, election, UtcTimestamp.from(Instant.now()));
    }

    private long lockHousehold(Member actor) {
        long household = actor.getHousehold().getId();
        jdbc.queryForObject("SELECT id FROM household WHERE id = ? FOR UPDATE", Long.class, household);
        if (jdbc.queryForObject("SELECT count(*) FROM member WHERE household_id = ? AND id = ? AND telegram_user_id = ?",
                Integer.class, household, actor.getId(), actor.getTelegramUserId()) != 1) {
            throw new IllegalArgumentException("Unknown household member");
        }
        return household;
    }

    private boolean currentMember(long household, long member) {
        return jdbc.queryForObject("SELECT count(*) FROM member WHERE household_id = ? AND id = ?",
                Integer.class, household, member) == 1;
    }

    public record Election(long id, String token, long householdId, long chat, long candidateId, String candidate,
                           int votes, int members, Instant expiresAt, boolean passed, Integer messageId) {
        public int needed() { return members / 2 + 1; }
    }
}
