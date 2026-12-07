package xyz.tcheeric.bottin.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordHistoryEntity;

import java.util.List;

/**
 * Append-only proof history. Callers only save and read.
 */
@Repository
public interface Nip05RecordHistoryRepository extends JpaRepository<Nip05RecordHistoryEntity, Long> {

    List<Nip05RecordHistoryEntity> findByRecordIdOrderByIdAsc(Long recordId);
}
