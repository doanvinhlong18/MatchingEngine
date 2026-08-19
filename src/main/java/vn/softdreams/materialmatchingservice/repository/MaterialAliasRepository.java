package vn.softdreams.materialmatchingservice.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import vn.softdreams.materialmatchingservice.domain.MaterialAlias;

public interface MaterialAliasRepository extends JpaRepository<MaterialAlias, UUID> {

    // Bulk select ca alias rieng cua company lan alias toan cuc (CompanyID null) trong 1 query -
    // dung muc 8.4's "Bulk SELECT ... khong qua cache" cho ca batch, khong lap tung token.
    @Query("select a from MaterialAlias a where a.companyId = :companyId or a.companyId is null")
    List<MaterialAlias> findApplicableAliases(@Param("companyId") UUID companyId);
}
