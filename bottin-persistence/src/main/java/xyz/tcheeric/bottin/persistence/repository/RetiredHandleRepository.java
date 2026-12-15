package xyz.tcheeric.bottin.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.tcheeric.bottin.persistence.entity.RetiredHandleEntity;

@Repository
public interface RetiredHandleRepository extends JpaRepository<RetiredHandleEntity, String> {
}
