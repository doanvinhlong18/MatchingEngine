package vn.softdreams.materialmatchingservice.search;

import java.util.List;

public interface RerankerClient {
    List<RerankOutcome> rerank(List<RerankRequest> requests);
}
