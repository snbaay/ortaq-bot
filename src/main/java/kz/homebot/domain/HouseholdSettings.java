package kz.homebot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "household_settings")
public class HouseholdSettings {
    @Id
    @Column(name = "household_id")
    private Long householdId;

    @Column(name = "manager_member_id")
    private Long managerMemberId;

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
}
