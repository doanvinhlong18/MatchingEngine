package vn.softdreams.materialmatchingservice.config.multirouting;

/**
 * Holds the routing key ("133_1" | "133_2" | "200_1" | "200_2") for the current call.
 * The key is set by {@link vn.softdreams.materialmatchingservice.grpc.GrpcRoutingInterceptor}
 * from gRPC metadata sent by the caller (dbtservice) and must not leak across threads,
 * hence the ThreadLocal + clear() on completion.
 */
public class MaterialMatchingDataSourceContextHolder {

    private static final ThreadLocal<String> context = new ThreadLocal<>();

    public static void set(String routingKey) {
        context.set(routingKey);
    }

    public static String get() {
        return context.get();
    }

    public static void clear() {
        context.remove();
    }
}
