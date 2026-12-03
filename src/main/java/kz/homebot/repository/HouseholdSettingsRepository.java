package kz.homebot.repository;

import kz.homebot.domain.HouseholdSettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HouseholdSettingsRepository extends JpaRepository<HouseholdSettings, Long> {
}
