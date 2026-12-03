package kz.homebot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalTime;

@Entity
@Table(name = "household_settings")
public class HouseholdSettings {
    public static final LocalTime DEFAULT_QUIET_FROM = LocalTime.of(22, 0);
    public static final LocalTime DEFAULT_QUIET_TO = LocalTime.of(8, 0);
    public static final LocalTime DEFAULT_EVENING_TIME = LocalTime.of(18, 30);

    @Id
    @Column(name = "household_id")
    private Long householdId;

    @Column(name = "manager_member_id")
    private Long managerMemberId;

    @Column(name = "quiet_from", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime quietFrom = DEFAULT_QUIET_FROM;

    @Column(name = "quiet_to", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime quietTo = DEFAULT_QUIET_TO;

    @Column(name = "cooking_reminder_enabled", nullable = false)
    private boolean cookingReminderEnabled = true;

    @Column(name = "cooking_reminder_time", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime cookingReminderTime = DEFAULT_EVENING_TIME;

    @Version
    private Integer version;

    protected HouseholdSettings() {}

    public HouseholdSettings(long householdId, long managerMemberId) {
        this.householdId = householdId;
        this.managerMemberId = managerMemberId;
    }

    public Long getManagerMemberId() {
        return managerMemberId;
    }

    public LocalTime getQuietFrom() { return quietFrom; }
    public LocalTime getQuietTo() { return quietTo; }
    public boolean isCookingReminderEnabled() { return cookingReminderEnabled; }
    public LocalTime getCookingReminderTime() { return cookingReminderTime; }
}
