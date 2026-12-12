package kz.homebot.repository;

import kz.homebot.domain.Household;
import kz.homebot.domain.Note;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import java.util.List;
import java.util.Optional;

public interface NoteRepository extends JpaRepository<Note, Long> {
    @EntityGraph(attributePaths = "author")
    List<Note> findTop10ByHouseholdAndDeletedFalseOrderByIdDesc(Household household);
    @EntityGraph(attributePaths = "author")
    Slice<Note> findByHouseholdAndDeletedFalseOrderByIdDesc(Household household, Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Note> findByIdAndHouseholdAndDeletedFalse(Long id, Household household);
}
