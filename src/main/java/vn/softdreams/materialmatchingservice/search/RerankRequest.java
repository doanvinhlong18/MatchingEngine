package vn.softdreams.materialmatchingservice.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class RerankRequest {
    private final String query;
    private final List<String> texts;

    public RerankRequest(String query, List<String> texts) {
        this.query = query == null ? "" : query;
        this.texts = Collections.unmodifiableList(new ArrayList<>(texts));
    }

    public String getQuery() { return query; }
    public List<String> getTexts() { return texts; }
}
