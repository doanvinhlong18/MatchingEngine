package vn.softdreams.materialmatchingservice.grpc;

import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.time.Instant;
import net.devh.boot.grpc.server.service.GrpcService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.softdreams.grpc.materialmatching.MatchRequest;
import vn.softdreams.grpc.materialmatching.MatchResponse;
import vn.softdreams.grpc.materialmatching.MaterialGoodsMatch;
import vn.softdreams.grpc.materialmatching.MaterialMatchingGrpcServiceGrpc;

/**
 * Phase 0 stub: always returns UNMATCHED for every description, one result per input in the
 * same order, so callers (dbtservice) can wire up the zip-by-index contract before the real
 * retrieval pipeline (Exact/Lexical/Fuzzy/Semantic - see material-goods-matching-plan.md mục 12)
 * exists.
 */
@GrpcService
public class MaterialMatchingGrpcServiceImpl extends MaterialMatchingGrpcServiceGrpc.MaterialMatchingGrpcServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(MaterialMatchingGrpcServiceImpl.class);

    @Override
    public void match(MatchRequest request, StreamObserver<MatchResponse> responseObserver) {
        Instant start = Instant.now();
        log.info("[gRPC<-mono] match | companyId={} count={}", request.getCompanyId(), request.getDescriptionsCount());
        try {
            MatchResponse.Builder builder = MatchResponse.newBuilder();
            for (int i = 0; i < request.getDescriptionsCount(); i++) {
                builder.addResults(MaterialGoodsMatch.newBuilder().setMatched(false).setScore(0).build());
            }
            log.info("[gRPC OK] match | {}ms | resultCount={}", Duration.between(start, Instant.now()).toMillis(), request.getDescriptionsCount());
            responseObserver.onNext(builder.build());
            responseObserver.onCompleted();
        } catch (Exception e) {
            log.error("[gRPC FAIL] match | {}ms | error={}", Duration.between(start, Instant.now()).toMillis(), e.getMessage(), e);
            responseObserver.onError(e);
        }
    }
}
