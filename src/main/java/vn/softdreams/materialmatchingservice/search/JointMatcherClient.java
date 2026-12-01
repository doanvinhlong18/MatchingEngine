package vn.softdreams.materialmatchingservice.search;

import java.util.List;

public interface JointMatcherClient {
    List<JointMatchOutcome> match(List<JointMatchRequest> requests);
}
