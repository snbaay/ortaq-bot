package kz.homebot.service;

import kz.homebot.domain.HouseholdSettings;
import kz.homebot.domain.Member;
import kz.homebot.repository.HouseholdSettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.Objects;

@Service
public class HouseholdSettingsService {
    private final HouseholdSettingsRepository settings;
    private final JdbcTemplate jdbc;

    public HouseholdSettingsService(HouseholdSettingsRepository settings, JdbcTemplate jdbc) {
        this.settings = settings;
        this.jdbc = jdbc;
    }

    public Preferences forHousehold(long household) {
        return settings.findById(household).map(row -> new Preferences(row.getManagerMemberId(),
                row.getQuietFrom(), row.getQuietTo(), row.isCookingReminderEnabled(), row.getCookingReminderTime()))
                .orElseGet(() -> new Preferences(null, HouseholdSettings.DEFAULT_QUIET_FROM, HouseholdSettings.DEFAULT_QUIET_TO,
                        true, HouseholdSettings.DEFAULT_EVENING_TIME));
    }

    @Transactional
    public boolean updateEvening(Member actor, Boolean enabled, LocalTime time) {
        if (time != null && (time.isBefore(LocalTime.of(17, 0)) || time.isAfter(LocalTime.of(21, 0))
                || time.getSecond() != 0 || time.getNano() != 0)) {
            throw new IllegalArgumentException("Invalid evening reminder time");
        }
        return jdbc.update("""
                UPDATE household_settings SET cooking_reminder_enabled = coalesce(?, cooking_reminder_enabled),
                    cooking_reminder_time = coalesce(?, cooking_reminder_time), version = version + 1
                WHERE household_id = ? AND manager_member_id = ?
                AND EXISTS (SELECT 1 FROM member WHERE id = ? AND household_id = ? AND telegram_user_id = ?)
                """, enabled, time, actor.getHousehold().getId(), actor.getId(), actor.getId(),
                actor.getHousehold().getId(), actor.getTelegramUserId()) == 1;
    }

    public record Preferences(Long managerId, LocalTime quietFrom, LocalTime quietTo,
                              boolean eveningEnabled, LocalTime eveningTime) {
        public boolean managedBy(Member member) {
            return Objects.equals(managerId, member.getId());
        }

        public boolean quietAt(LocalTime time) {
            if (quietFrom.equals(quietTo)) {
                return false;
            }
            return quietFrom.isBefore(quietTo) ? !time.isBefore(quietFrom) && time.isBefore(quietTo)
                    : !time.isBefore(quietFrom) || time.isBefore(quietTo);
        }
    }
}
