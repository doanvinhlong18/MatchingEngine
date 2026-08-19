package vn.softdreams.materialmatchingservice.repository;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsMappingHistory;

public interface MaterialGoodsMappingHistoryRepository extends JpaRepository<MaterialGoodsMappingHistory, UUID> {
}
