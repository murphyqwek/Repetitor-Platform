package tutor.notificationservice;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NotificationEventConsumerTest {
    private static final String TOPIC = "education.schedule.v1";
    @SuppressWarnings("unchecked")
    private final java.util.function.Consumer<ConsumerRecord<byte[], byte[]>> recorder = mock(java.util.function.Consumer.class);
    private final NotificationEventConsumer listener = new NotificationEventConsumer("kafka:29092", TOPIC,
            "notification-education-v1", "latest", recorder);
    private final TopicPartition partition = new TopicPartition(TOPIC, 0);
    private final Map<TopicPartition, OffsetAndMetadata> offsets = Map.of(partition, new OffsetAndMetadata(8));

    @Test
    void acknowledgesOnlyAfterRecording() {
        var client = clientWithInvalidRecord();
        listener.consumeOnce(client);

        var order = inOrder(recorder, client);
        order.verify(recorder).accept(any());
        order.verify(client).commitSync(eq(offsets), any(Duration.class));
    }

    @Test
    void keepsKafkaOffsetWhenInboxWriteFails() {
        var client = clientWithInvalidRecord();
        doThrow(new DataAccessResourceFailureException("test")).when(recorder).accept(any());

        assertThrows(DataAccessResourceFailureException.class, () -> listener.consumeOnce(client));
        verify(client, never()).commitSync(anyMap(), any(Duration.class));
    }

    @SuppressWarnings("unchecked")
    private Consumer<byte[], byte[]> clientWithInvalidRecord() {
        Consumer<byte[], byte[]> client = mock(Consumer.class);
        var record = new ConsumerRecord<byte[], byte[]>(TOPIC, 0, 7, null, null);
        var batch = new ConsumerRecords<>(Map.of(partition, List.of(record)), offsets);
        when(client.poll(any(Duration.class))).thenReturn(batch);
        return client;
    }
}
