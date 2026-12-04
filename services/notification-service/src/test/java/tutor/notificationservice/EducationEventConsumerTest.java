package tutor.notificationservice;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EducationEventConsumerTest {
    private final EducationEventsSettings settings = new EducationEventsSettings("http://education", "", "kafka:29092",
            "education.schedule.v1", "notification-education-v1", "latest", ZoneId.of("Europe/Moscow"));
    private final EducationScheduleEvents events = new EducationScheduleEvents(new ObjectMapper());
    private final EducationNotificationStore store = mock(EducationNotificationStore.class);
    private final EducationEventConsumer listener = new EducationEventConsumer(settings, events, store);
    private final TopicPartition partition = new TopicPartition(settings.topic(), 0);
    private final Map<TopicPartition, OffsetAndMetadata> offsets = Map.of(partition, new OffsetAndMetadata(8));

    @Test
    void acknowledgesOnlyAfterRecordingTheDiagnostic() {
        var client = clientWithInvalidRecord();
        listener.consumeOnce(client);

        var order = inOrder(store, client);
        order.verify(store).record(events.decode(settings.topic(), 0, 7, null, null));
        order.verify(client).commitSync(eq(offsets), any(Duration.class));
    }

    @Test
    void keepsKafkaOffsetWhenInboxWriteFails() {
        var client = clientWithInvalidRecord();
        doThrow(new DataAccessResourceFailureException("test")).when(store).record(any());

        assertThrows(DataAccessResourceFailureException.class, () -> listener.consumeOnce(client));
        verify(client, never()).commitSync(anyMap(), any(Duration.class));
    }

    @SuppressWarnings("unchecked")
    private Consumer<byte[], byte[]> clientWithInvalidRecord() {
        Consumer<byte[], byte[]> client = mock(Consumer.class);
        var record = new ConsumerRecord<byte[], byte[]>(settings.topic(), 0, 7, null, null);
        var batch = new ConsumerRecords<>(Map.of(partition, List.of(record)), offsets);
        when(client.poll(any(Duration.class))).thenReturn(batch);
        return client;
    }
}
