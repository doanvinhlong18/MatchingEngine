package vn.softdreams.materialmatchingservice.retrieval;

import java.util.List;
import vn.softdreams.materialmatchingservice.domain.Candidate;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;

/**
 * Phase 1 only: {@code pool} is a plain SQL Server candidate list (see
 * MaterialGoodsCandidateRepository), NOT an Elasticsearch response - this whole retrieval package
 * gets replaced by native Elasticsearch queries in Phase 2 (mục 12.2/12.4), except
 * TokenSetRetriever which survives as a secondary refinement (mục 12.3).
 */
public interface CandidateRetriever {
    List<Candidate> retrieve(QueryFeatures query, List<MaterialGoodsCandidateRow> pool);
}
