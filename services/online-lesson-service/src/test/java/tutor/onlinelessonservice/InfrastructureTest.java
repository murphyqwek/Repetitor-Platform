package tutor.onlinelessonservice;

import com.mongodb.client.MongoClients;
import io.livekit.server.RoomServiceClient;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.apache.kafka.clients.admin.Admin;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnabledIfEnvironmentVariable(named = "LESSON_INFRA_TEST", matches = "true")
class InfrastructureTest {
    @Test
    void exposesHealthProbesAndRequiresAuthenticationForRooms() throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        assertThat(get(client, "/actuator/health/liveness")).isEqualTo(200);
        assertThat(get(client, "/actuator/health/readiness")).isEqualTo(200);
        assertThat(get(client, "/api/v1/online-lessons/" + UUID.randomUUID())).isEqualTo(401);
    }

    @Test
    void mongoCommitsAndRollsBackBoardAndReceiptTogether() {
        try (var client = MongoClients.create(env("LESSON_MONGO_URI"));
             var session = client.startSession()) {
            var db = client.getDatabase("online_lesson");
            var testId = UUID.randomUUID().toString();
            var board = db.getCollection("smoke_board_" + testId);
            var receipts = db.getCollection("smoke_receipts_" + testId);
            try {
                db.createCollection(board.getNamespace().getCollectionName());
                db.createCollection(receipts.getNamespace().getCollectionName());
                session.startTransaction();
                board.insertOne(session, new Document("_id", testId));
                receipts.insertOne(session, new Document("_id", testId));
                session.abortTransaction();
                assertThat(board.countDocuments(eq("_id", testId))).isZero();
                assertThat(receipts.countDocuments(eq("_id", testId))).isZero();

                session.withTransaction(() -> {
                    board.insertOne(session, new Document("_id", testId));
                    receipts.insertOne(session, new Document("_id", testId));
                    return null;
                });
                assertThat(board.countDocuments(eq("_id", testId))).isEqualTo(1);
                assertThat(receipts.countDocuments(eq("_id", testId))).isEqualTo(1);
            } finally {
                board.drop();
                receipts.drop();
            }
        }
    }

    @Test
    void storageRoundTripKeepsObjectsPrivate() throws Exception {
        var bucket = "online-lesson-private";
        var key = "files/smoke/" + UUID.randomUUID();
        byte[] data = {10, 20, 30};
        var endpoint = env("LESSON_S3_ENDPOINT");
        var client = MinioClient.builder().endpoint(endpoint)
                .credentials(env("LESSON_S3_ACCESS_KEY"), env("LESSON_S3_SECRET_KEY")).build();
        var anonymous = MinioClient.builder().endpoint(endpoint).build();
        var get = GetObjectArgs.builder().bucket(bucket).object(key).build();
        client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                .stream(new ByteArrayInputStream(data), data.length, -1).build());
        try {
            try (var response = client.getObject(get)) {
                assertThat(response.readAllBytes()).isEqualTo(data);
            }
            assertThat(assertThrows(ErrorResponseException.class, () -> anonymous.getObject(get))
                    .errorResponse().code()).isEqualTo("AccessDenied");
            assertThat(assertThrows(ErrorResponseException.class, () -> client.getObject(
                    GetObjectArgs.builder().bucket(env("EDUCATION_S3_BUCKET")).object(key).build()))
                    .errorResponse().code()).isEqualTo("AccessDenied");
        } finally {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
        }
    }

    @Test
    void liveKitCreatesAndDeletesExplicitRoom() throws Exception {
        var client = RoomServiceClient.createClient(env("LIVEKIT_URL"), env("LIVEKIT_API_KEY"), env("LIVEKIT_API_SECRET"));
        var name = "smoke-" + UUID.randomUUID();
        try {
            var created = client.createRoom(name, 30, 10).execute();
            assertThat(created.isSuccessful()).as("create room HTTP status %s", created.code()).isTrue();
            assertThat(created.body()).isNotNull();
            assertThat(created.body().getName()).isEqualTo(name);
            assertThat(created.body().getMaxParticipants()).isEqualTo(10);
        } finally {
            assertThat(client.deleteRoom(name).execute().isSuccessful()).isTrue();
        }
        var remaining = client.listRooms().execute();
        assertThat(remaining.isSuccessful()).isTrue();
        assertThat(remaining.body()).noneMatch(room -> room.getName().equals(name));
    }

    @Test
    void kafkaBrokerIsReachable() throws Exception {
        try (var client = Admin.create(Map.of("bootstrap.servers", env("LESSON_KAFKA_BOOTSTRAP_SERVERS")))) {
            assertThat(client.describeCluster().clusterId().get(10, TimeUnit.SECONDS)).isNotBlank();
        }
    }

    private static int get(HttpClient client, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(env("LESSON_HTTP_URL") + path))
                .timeout(Duration.ofSeconds(5)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static String env(String key) {
        var value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing environment variable " + key);
        return value;
    }
}
