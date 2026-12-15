package vn.softdreams.materialmatchingservice.search;

import io.grpc.Context;
import java.util.Map;
import java.util.function.BiConsumer;

/** Optional observer. No collector or serving-policy changes in normal requests. */
public final class MatchingTrace {
    public static final Context.Key<BiConsumer<String, Map<String, Object>>> OBSERVER = Context.key("matching-trace");
    private MatchingTrace() {}
    public static void event(String stage, Map<String, Object> fields) {
        BiConsumer<String, Map<String, Object>> observer = OBSERVER.get();
        if (observer != null) { observer.accept(stage, fields); }
    }
}
