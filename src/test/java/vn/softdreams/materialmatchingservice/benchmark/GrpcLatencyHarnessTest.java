package vn.softdreams.materialmatchingservice.benchmark;

import java.util.*;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.search.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class GrpcLatencyHarnessTest {
    QueryFeatures query() { return new QueryFeatures("exact", "exact", "exact", "exact", List.of("exact"), Map.of()); }
    List<HybridMaterialCandidate> pool(int n) {
        List<HybridMaterialCandidate> rows=new ArrayList<>();
        for(int i=0;i<n;i++) {
            MaterialSearchDocument d=new MaterialSearchDocument();d.setMaterialGoodsId("c"+i);d.setMaterialGoodsName("same description");
            rows.add(new HybridMaterialCandidate(d,1,true,1,1,0,null,null));
        }
        return rows;
    }
    @Test void missingCandidatesDoNotPadOrCallModel() {
        JointMatcherClient model=mock(JointMatcherClient.class);
        List<AdaptiveQueryResult> rows=GrpcLatencyHarness.selectAllJoint(List.of(pool(4)),List.of(query()),model);
        verifyNoInteractions(model);assertThat(rows.get(0).getCandidates()).hasSize(4);
        assertThat(rows.get(0).getDecision()).isEqualTo(AdaptiveQueryResult.Decision.BASELINE_SELECTED);
    }
    @Test void exactAndIdenticalDescriptionsStillCallModelAndMapByPosition() {
        JointMatcherClient model=mock(JointMatcherClient.class);
        when(model.match(anyList())).thenAnswer(call->{
            List<JointMatchRequest> groups=call.getArgument(0);
            assertThat(groups.get(0).getCandidates()).extracting(MaterialSearchDocument::getMaterialGoodsId)
                .containsExactly("c0","c1","c2","c3","c4");
            return List.of(JointMatchOutcome.success(List.of(),List.of(0d,0d,0d,1d,0d,0d),3));
        });
        List<AdaptiveQueryResult> rows=GrpcLatencyHarness.selectAllJoint(List.of(pool(5)),List.of(query()),model);
        assertThat(rows.get(0).getCandidates().get(0).getDocument().getMaterialGoodsId()).isEqualTo("c3");
        verify(model).match(anyList());
    }
    @Test void noneIsSuccessButInfrastructureFailureIsFallback() {
        JointMatcherClient model=mock(JointMatcherClient.class);
        when(model.match(anyList())).thenReturn(List.of(
            JointMatchOutcome.success(List.of(),List.of(0d,0d,0d,0d,0d,1d),5),JointMatchOutcome.failure("timeout")));
        List<AdaptiveQueryResult> rows=GrpcLatencyHarness.selectAllJoint(List.of(pool(5),pool(5)),List.of(query(),query()),model);
        assertThat(rows.get(0).isAbstention()).isTrue();assertThat(rows.get(0).isFallback()).isFalse();
        assertThat(rows.get(1).isFallback()).isTrue();assertThat(rows.get(1).getReason()).isEqualTo("timeout");
    }
    @Test void duplicateIdsAreRejectedBeforeCallingModel() {
        List<HybridMaterialCandidate> pool=pool(5);pool.set(4,pool.get(0));JointMatcherClient model=mock(JointMatcherClient.class);
        assertThatThrownBy(()->GrpcLatencyHarness.selectAllJoint(List.of(pool),List.of(query()),model)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(model);
    }
}
