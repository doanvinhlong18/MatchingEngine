package vn.softdreams.materialmatchingservice.grpc;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;

/**
 * Reads the "routing-key" metadata dbtservice sends on every call (see
 * material-goods-matching-plan.md mục 0.6) and sets it as the ThreadLocal lookup key for
 * {@link vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingRoutingDataSource}.
 * Mirrors dbtservice's own vn.softdreams.dbtservice.grpc.GrpcDataSourceInterceptor pattern.
 */
@GrpcGlobalServerInterceptor
public class GrpcRoutingInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(GrpcRoutingInterceptor.class);

    private static final Metadata.Key<String> ROUTING_KEY = Metadata.Key.of("routing-key", Metadata.ASCII_STRING_MARSHALLER);

    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
        String routingKey = headers.get(ROUTING_KEY);
        String method = call.getMethodDescriptor().getBareMethodName();

        // startCall BEFORE setting the ThreadLocal - the listener sets it again in onHalfClose,
        // which is where a unary RPC actually runs (same ordering as dbtservice's interceptor).
        ServerCall.Listener<Q> delegate = next.startCall(call, headers);

        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(delegate) {
            @Override
            public void onHalfClose() {
                MaterialMatchingDataSourceContextHolder.set(routingKey);
                log.info(
                    "[gRPC] method={} routingKey={} -> routing DB={}",
                    method,
                    routingKey,
                    routingKey != null ? routingKey : "NONE (caller bug - will fail fast)"
                );
                try {
                    super.onHalfClose();
                } finally {
                    MaterialMatchingDataSourceContextHolder.clear();
                }
            }

            @Override
            public void onCancel() {
                MaterialMatchingDataSourceContextHolder.clear();
                super.onCancel();
            }
        };
    }
}
