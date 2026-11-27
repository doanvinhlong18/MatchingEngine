package vn.softdreams.materialmatchingservice.habit;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository.Current;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository.Event;

class HabitBatchProcessorTest {
    private static final UUID COMPANY = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID GOODS = UUID.fromString("00000000-0000-0000-0000-000000000201");

    @Test
    void deletionBeforePendingSelectionCreatesWatermarkWithoutEvidence() {
        HabitMappingRepository repository = mock(HabitMappingRepository.class);
        HabitBatchProcessor processor = new HabitBatchProcessor(repository, mock(QueryProcessor.class));
        Event deletion = event(null, "DELETE", LocalDateTime.of(2026, 11, 16, 12, 0));

        processor.apply(deletion, "");

        verify(repository).findCurrent(COMPANY, "invoice", "line");
        verify(repository).insertCurrent(eq(deletion), eq(HabitKey.VERSION), eq(""), isNull());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void deletionOfCurrentSelectionReversesEvidence() {
        HabitMappingRepository repository = mock(HabitMappingRepository.class);
        Current current = new Current("user-1", 1, "key", GOODS,
            null, "earlier", LocalDateTime.of(2026, 11, 16, 11, 0));
        when(repository.findCurrent(COMPANY, "invoice", "line")).thenReturn(current);
        HabitBatchProcessor processor = new HabitBatchProcessor(repository, mock(QueryProcessor.class));
        Event deletion = event(null, "DELETE", LocalDateTime.of(2026, 11, 16, 12, 0));

        processor.apply(deletion, "");

        verify(repository).adjust(COMPANY, "user-1", 1, "key", GOODS, -1, 0);
        verify(repository).updateCurrent(deletion, HabitKey.VERSION, "key", null);
    }

    private static Event event(UUID goods, String action, LocalDateTime created) {
        return new Event(UUID.randomUUID(), COMPANY, "user-1", "invoice", "line", null,
            goods, null, "event", created, action);
    }
}
