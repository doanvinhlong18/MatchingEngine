package vn.softdreams.materialmatchingservice.cdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CdcNormalizerOffsetTest {
    private CdcChangeMapper mapper;
    private CdcKafkaPublisher publisher;
    private CdcFailureClassifier classifier;
    private KafkaConsumer<String, String> consumer;
    private TestLifecycle lifecycle;

    @BeforeEach
    void setUp() throws Exception {
        mapper = mock(CdcChangeMapper.class);
        publisher = mock(CdcKafkaPublisher.class);
        classifier = mock(CdcFailureClassifier.class);
        consumer = mock(KafkaConsumer.class);
        lifecycle = new TestLifecycle(new CdcNormalizerProperties(), mapper, publisher, classifier);
        Field field = CdcNormalizerLifecycle.class.getDeclaredField("running");
        field.setAccessible(true);
        ((AtomicBoolean) field.get(lifecycle)).set(true);
    }

    @Test
    void poisonAt100IsDlqAckedThen101CanCommit() {
        ConsumerRecord<String, String> r100 = record(100L);
        ConsumerRecord<String, String> r101 = record(101L);
        PoisonCdcRecordException poison = new PoisonCdcRecordException("bad schema");
        when(mapper.map(r100)).thenThrow(poison);
        when(mapper.map(r101)).thenReturn(List.of());

        lifecycle.handleRawRecord(consumer, r100);
        lifecycle.handleRawRecord(consumer, r101);

        verify(publisher).publishDlq(any(OriginalCdcRecordV1.class), org.mockito.ArgumentMatchers.eq("POISON"), any(), org.mockito.ArgumentMatchers.eq(1));
        assertCommittedOffsets(101L, 102L);
    }

    @Test
    void transientAt100IsRetryAckedThen101CanCommit() {
        ConsumerRecord<String, String> r100 = record(100L);
        ConsumerRecord<String, String> r101 = record(101L);
        RuntimeException transientFailure = new RuntimeException("database unavailable");
        when(mapper.map(r100)).thenThrow(transientFailure);
        when(mapper.map(r101)).thenReturn(List.of());
        when(classifier.isTransient(transientFailure)).thenReturn(true);

        lifecycle.handleRawRecord(consumer, r100);
        lifecycle.handleRawRecord(consumer, r101);

        verify(publisher).publishRetry(
            any(OriginalCdcRecordV1.class),
            org.mockito.ArgumentMatchers.eq("material-change-normalizer-retry-1m-v1"),
            org.mockito.ArgumentMatchers.eq(4),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.eq(transientFailure),
            org.mockito.ArgumentMatchers.isNull()
        );
        assertCommittedOffsets(101L, 102L);
    }

    @Test
    void unknownAt100StoresDiagnosticPausesAndNeverCommitsPastIt() {
        ConsumerRecord<String, String> r100 = record(100L);
        IllegalStateException bug = new IllegalStateException("programming bug");
        when(mapper.map(r100)).thenThrow(bug);
        when(classifier.isTransient(bug)).thenReturn(false);

        lifecycle.handleRawRecord(consumer, r100);

        TopicPartition partition = new TopicPartition(r100.topic(), r100.partition());
        verify(publisher).publishDlq(any(OriginalCdcRecordV1.class), org.mockito.ArgumentMatchers.eq("UNKNOWN_PAUSED"), org.mockito.ArgumentMatchers.eq(bug), org.mockito.ArgumentMatchers.eq(1));
        verify(consumer).seek(partition, 100L);
        verify(consumer).pause(java.util.Collections.singleton(partition));
        verify(consumer, never()).commitSync(anyMap());
    }

    @Test
    void publishFailureSeeksRawOffsetAndDoesNotCommit() {
        ConsumerRecord<String, String> record = record(100L);
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        when(mapper.map(record)).thenReturn(List.of());
        when(consumer.assignment()).thenReturn(java.util.Collections.singleton(partition));
        doThrow(new KafkaPublishException("broker unavailable", new RuntimeException()))
            .when(publisher).publishDirty(any());

        lifecycle.handleRawRecord(consumer, record);

        verify(consumer).seek(partition, 100L);
        verify(consumer, never()).commitSync(anyMap());
    }

    @Test
    void commitFailureAfterDirtyAckSeeksForDuplicateSafeReplay() {
        ConsumerRecord<String, String> record = record(100L);
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        when(mapper.map(record)).thenReturn(List.of());
        when(consumer.assignment()).thenReturn(java.util.Collections.singleton(partition));
        doThrow(new RuntimeException("coordinator unavailable")).when(consumer).commitSync(anyMap());

        lifecycle.handleRawRecord(consumer, record);

        verify(publisher).publishDirty(any());
        verify(consumer).seek(partition, 100L);
    }

    private ConsumerRecord<String, String> record(long offset) {
        return new ConsumerRecord<>("cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoods", 0, offset, "key", "value");
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private void assertCommittedOffsets(long... expected) {
        ArgumentCaptor<Map> captor = ArgumentCaptor.forClass(Map.class);
        verify(consumer, times(expected.length)).commitSync(captor.capture());
        assertThat(captor.getAllValues()).extracting(map -> {
            OffsetAndMetadata value = (OffsetAndMetadata) map.values().iterator().next();
            return value.offset();
        }).containsExactly(java.util.Arrays.stream(expected).boxed().toArray(Long[]::new));
    }

    private static class TestLifecycle extends CdcNormalizerLifecycle {
        TestLifecycle(CdcNormalizerProperties p, CdcChangeMapper m, CdcKafkaPublisher k, CdcFailureClassifier f) {
            super(p, m, k, f, new ObjectMapper(), new SimpleMeterRegistry());
        }

        @Override
        protected void sleep(long millis) {}
    }
}
