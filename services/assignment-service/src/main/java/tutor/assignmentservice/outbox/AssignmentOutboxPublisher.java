package tutor.assignmentservice.outbox;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "assignment.kafka.outbox-enabled", havingValue = "true")
@Slf4j
class AssignmentOutboxPublisher {
    private final AssignmentOutboxRepository events;
    private final KafkaProducer<String, String> producer;
    private final String topic;
    private final Clock clock;

    AssignmentOutboxPublisher(AssignmentOutboxRepository events, Clock clock,
                              @Value("${assignment.kafka.bootstrap-servers}") String bootstrap,
                              @Value("${assignment.kafka.events-topic}") String topic) {
        this.events = events;
        this.clock = clock;
        this.topic = topic;
        this.producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 1500,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 2500,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 4000,
                ProducerConfig.LINGER_MS_CONFIG, 0), new StringSerializer(), new StringSerializer());
    }

    @Transactional
    @Scheduled(fixedDelay = 1000)
    public void publish() {
        var pending = events.nextReady(clock.instant());
        if (pending.isEmpty()) return;
        var event = pending.get();
        try {
            producer.send(new ProducerRecord<>(topic, event.aggregateId.toString(), event.payload))
                    .get(4500, TimeUnit.MILLISECONDS);
            event.publishedAt = clock.instant();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            event.attempts++;
            event.availableAt = clock.instant().plusSeconds(1L << Math.min(event.attempts, 8));
            log.warn("Assignment event {} awaits Kafka delivery ({})", event.id, ex.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() { producer.close(Duration.ofSeconds(2)); }
}
