package tutor.notificationservice;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

class EducationEventConsumer implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(EducationEventConsumer.class);
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(5);
    private final EducationEventsSettings settings;
    private final EducationScheduleEvents events;
    private final EducationNotificationStore store;
    private volatile boolean running;
    private volatile Consumer<byte[], byte[]> consumer;
    private Thread thread;

    EducationEventConsumer(EducationEventsSettings settings, EducationScheduleEvents events, EducationNotificationStore store) {
        this.settings = settings;
        this.events = events;
        this.store = store;
    }

    private Consumer<byte[], byte[]> createConsumer() {
        return new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, settings.bootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, settings.groupId(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, settings.offsetReset(),
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false,
                ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 50));
    }

    @Override public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::run, "notification-education-kafka");
        thread.setDaemon(true);
        thread.start();
    }

    @Override public synchronized void stop() {
        running = false;
        var current = consumer;
        if (current != null) current.wakeup();
        if (thread != null) {
            try {
                thread.join(4000);
                if (thread.isAlive()) thread.interrupt();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override public boolean isRunning() {
        return running;
    }

    private void run() {
        while (running) {
            try {
                var current = createConsumer();
                consumer = current;
                try {
                    if (!running) return;
                    subscribe(current);
                    while (running) consumeOnce(current);
                } finally {
                    consumer = null;
                    current.close(Duration.ofSeconds(2));
                }
            } catch (WakeupException ex) {
                if (running) LOG.warn("Education Kafka consumer woke up unexpectedly");
            } catch (RuntimeException ex) {
                if (running) LOG.warn("Education Kafka ingestion interrupted errorType={}", ex.getClass().getSimpleName());
            }
            if (running) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    void subscribe(Consumer<byte[], byte[]> current) {
        current.subscribe(List.of(settings.topic()), new ConsumerRebalanceListener() {
            @Override public void onPartitionsRevoked(Collection<TopicPartition> partitions) {}

            @Override public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
                if (partitions.isEmpty()) return;
                var committed = current.committed(Set.copyOf(partitions), IO_TIMEOUT);
                var starting = new HashMap<TopicPartition, OffsetAndMetadata>();
                for (var partition : partitions) {
                    if (committed.get(partition) == null) {
                        starting.put(partition, new OffsetAndMetadata(current.position(partition, IO_TIMEOUT)));
                    }
                }
                // Preserve the initial position across a crash before the first successful database write.
                if (!starting.isEmpty()) current.commitSync(starting, IO_TIMEOUT);
            }
        });
    }

    void consumeOnce(Consumer<byte[], byte[]> current) {
        var batch = current.poll(Duration.ofMillis(500));
        if (batch.isEmpty()) return;
        for (var record : batch) {
            store.record(events.decode(record.topic(), record.partition(), record.offset(), record.key(), record.value()));
        }
        current.commitSync(batch.nextOffsets(), IO_TIMEOUT);
    }
}
