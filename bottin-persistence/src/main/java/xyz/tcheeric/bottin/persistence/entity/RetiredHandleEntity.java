package xyz.tcheeric.bottin.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * A handle its key released (V6). Under enforce it cannot be registered again.
 */
@Entity
@Table(name = "retired_handles")
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class RetiredHandleEntity {

    @Id
    @Column(name = "handle", length = 512)
    private String handle;

    @Column(name = "retired_at", nullable = false)
    private Instant retiredAt;
}
