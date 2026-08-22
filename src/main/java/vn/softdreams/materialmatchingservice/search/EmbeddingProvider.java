package vn.softdreams.materialmatchingservice.search;

import java.util.List;

public interface EmbeddingProvider {
    List<float[]> embedQueries(List<String> texts);
    List<float[]> embedPassages(List<String> texts);
    String modelId();
    int dimensions();
}
