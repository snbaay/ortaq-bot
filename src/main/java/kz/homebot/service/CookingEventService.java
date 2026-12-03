package kz.homebot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.domain.Member;
import kz.homebot.repository.MemberRepository;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
public class CookingEventService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Almaty");
    public static final int TEXT_LIMIT = 200;
    private static final RowMapper<Header> HEADER = (rs, row) -> new Header(rs.getLong("id"),
            rs.getObject("cook_date", LocalDate.class), rs.getInt("occasion_no"),
            rs.getLong("confirmed_by_member_id"), UtcTimestamp.instant(rs.getObject("confirmed_at", LocalDateTime.class)),
            rs.getString("note"), rs.getInt("version"));

    private final JdbcTemplate jdbc;
    private final MemberRepository members;
    private final CookingScheduleService schedules;
    private final ObjectMapper json;

    public CookingEventService(JdbcTemplate jdbc, MemberRepository members, CookingScheduleService schedules,
                               ObjectMapper json) {
        this.jdbc = jdbc;
        this.members = members;
        this.schedules = schedules;
        this.json = json;
    }

    @Transactional
    public Event confirm(Member confirmer, LocalDate date, Collection<Long> actualIds, String note) {
        long household = lockHousehold(confirmer);
        var existing = headerForDay(household, date, 1);
        if (existing.isPresent()) {
            return event(existing.get());
        }
        List<Cook> actual = validCooks(confirmer, actualIds);
        String cleanNote = shortText(note, false);
        List<Cook> scheduled = schedules.effectiveCooks(confirmer.getHousehold(), date).stream()
                .map(CookingEventService::cook).toList();
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO cooking_event(household_id, cook_date, confirmed_by_member_id, confirmed_at, note)
                    VALUES (?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            statement.setLong(1, household);
            statement.setObject(2, date);
            statement.setLong(3, confirmer.getId());
            statement.setObject(4, UtcTimestamp.from(Instant.now()));
            statement.setString(5, cleanNote);
            return statement;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        insertCooks(id, scheduled, "SCHEDULED");
        insertCooks(id, actual, "ACTUAL");
        return event(header(household, id).orElseThrow());
    }

    @Transactional(readOnly = true)
    public Optional<Event> forDay(Member member, LocalDate date) {
        return headerForDay(requireMember(member), date, 1).map(this::event);
    }

    @Transactional(readOnly = true)
    public Optional<Event> find(Member member, long id) {
        return header(requireMember(member), id).map(this::event);
    }

    @Transactional
    public Optional<Event> correct(Member editor, long id, int expectedVersion,
                                   Collection<Long> actualIds, String reason, String confirmationKey) {
        long household = lockHousehold(editor);
        var header = header(household, id).orElse(null);
        if (header == null || header.confirmerId() != editor.getId()) {
            return Optional.empty();
        }
        if (jdbc.queryForObject("""
                SELECT count(*) FROM cooking_correction WHERE event_id = ? AND confirmation_key = ?
                AND editor_member_id = ?
                """, Integer.class, id, confirmationKey, editor.getId()) > 0) {
            return Optional.of(event(header));
        }
        if (header.version() != expectedVersion) {
            return Optional.empty();
        }
        String cleanReason = shortText(reason, true);
        var before = cooks(id, "ACTUAL");
        var after = validCooks(editor, actualIds);
        if (before.stream().map(Cook::id).toList().equals(after.stream().map(Cook::id).toList())) {
            return Optional.empty();
        }
        jdbc.update("""
                INSERT INTO cooking_correction(event_id, editor_member_id, edited_at, reason,
                    before_json, after_json, confirmation_key) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, editor.getId(), UtcTimestamp.from(Instant.now()), cleanReason,
                encode(before), encode(after), confirmationKey);
        jdbc.update("DELETE FROM cooking_event_cook WHERE event_id = ? AND cook_role = 'ACTUAL'", id);
        insertCooks(id, after, "ACTUAL");
        jdbc.update("UPDATE cooking_event SET version = version + 1 WHERE id = ?", id);
        return header(household, id).map(this::event);
    }

    public List<Cook> candidates(Member member) {
        requireMember(member);
        return members.findByHousehold(member.getHousehold()).stream().map(CookingEventService::cook)
                .sorted(Comparator.comparingLong(Cook::id)).toList();
    }

    public static String shortText(String input, boolean required) {
        String text = input == null ? "" : input.strip();
        if (text.length() > TEXT_LIMIT || text.chars().anyMatch(Character::isISOControl) || required && text.isEmpty()) {
            throw new IllegalArgumentException("Invalid cooking text");
        }
        return text.isEmpty() ? null : text;
    }

    private long lockHousehold(Member member) {
        long household = requireMember(member);
        return jdbc.queryForObject("SELECT id FROM household WHERE id = ? FOR UPDATE", Long.class, household);
    }

    private long requireMember(Member member) {
        long household = member.getHousehold().getId();
        if (jdbc.queryForObject("""
                SELECT count(*) FROM member WHERE id = ? AND household_id = ? AND telegram_user_id = ?
                """, Integer.class, member.getId(), household, member.getTelegramUserId()) != 1) {
            throw new IllegalArgumentException("Unknown household member");
        }
        return household;
    }

    private List<Cook> validCooks(Member member, Collection<Long> ids) {
        var distinctIds = new HashSet<>(ids);
        var result = candidates(member).stream().filter(cook -> distinctIds.contains(cook.id())).toList();
        if (result.isEmpty() || result.size() != distinctIds.size()) {
            throw new IllegalArgumentException("Invalid actual cooks");
        }
        return result;
    }

    private Optional<Header> header(long household, long id) {
        return jdbc.query("SELECT * FROM cooking_event WHERE household_id = ? AND id = ?", HEADER, household, id)
                .stream().findFirst();
    }

    private Optional<Header> headerForDay(long household, LocalDate date, int occasion) {
        return jdbc.query("SELECT * FROM cooking_event WHERE household_id = ? AND cook_date = ? AND occasion_no = ?",
                HEADER, household, date, occasion).stream().findFirst();
    }

    private Event event(Header header) {
        long id = header.id();
        var corrections = jdbc.query("SELECT * FROM cooking_correction WHERE event_id = ? ORDER BY id",
                (rs, row) -> new Correction(rs.getLong("editor_member_id"),
                        UtcTimestamp.instant(rs.getObject("edited_at", LocalDateTime.class)), rs.getString("reason"),
                        decode(rs.getString("before_json")), decode(rs.getString("after_json"))), id);
        return new Event(id, header.date(), header.occasion(), header.confirmerId(), header.confirmedAt(), header.note(),
                header.version(), cooks(id, "SCHEDULED"), cooks(id, "ACTUAL"), List.copyOf(corrections));
    }

    private List<Cook> cooks(long id, String role) {
        return List.copyOf(jdbc.query("""
                SELECT member_id, display_name FROM cooking_event_cook
                WHERE event_id = ? AND cook_role = ? ORDER BY member_id
                """, (rs, row) -> new Cook(rs.getLong("member_id"), rs.getString("display_name")), id, role));
    }

    private void insertCooks(long event, List<Cook> cooks, String role) {
        jdbc.batchUpdate("INSERT INTO cooking_event_cook(event_id, member_id, display_name, cook_role) VALUES (?, ?, ?, ?)",
                cooks.stream().map(cook -> new Object[]{event, cook.id(), cook.name(), role}).toList());
    }

    private String encode(List<Cook> cooks) {
        try {
            return json.writeValueAsString(cooks);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to save cooking correction", failure);
        }
    }

    private List<Cook> decode(String snapshot) {
        try {
            return List.copyOf(json.readValue(snapshot, new TypeReference<List<Cook>>() {}));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid cooking correction", failure);
        }
    }

    private static Cook cook(Member member) {
        return new Cook(member.getId(), member.getDisplayName());
    }

    private record Header(long id, LocalDate date, int occasion, long confirmerId, Instant confirmedAt,
                          String note, int version) {}

    public record Cook(long id, String name) {}

    public record Correction(long editorId, Instant editedAt, String reason, List<Cook> before, List<Cook> after) {}

    public record Event(long id, LocalDate date, int occasion, long confirmerId, Instant confirmedAt, String note,
                        int version, List<Cook> scheduled, List<Cook> actual, List<Correction> corrections) {}
}
