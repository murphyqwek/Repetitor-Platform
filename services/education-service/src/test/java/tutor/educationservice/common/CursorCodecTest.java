package tutor.educationservice.common;

import java.time.*;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tutor.educationservice.TestJwt;
import tutor.educationservice.common.error.ApiException;
import tutor.educationservice.common.pagination.*;
import static org.assertj.core.api.Assertions.*;

class CursorCodecTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T00:00:00Z"), ZoneOffset.UTC);
    private final CursorCodec codec = new CursorCodec(new CursorProperties(TestJwt.CURSOR_KEY), clock);
    private final CursorCodec.Position position = new CursorCodec.Position(clock.instant().plusNanos(123456789), UUID.randomUUID());

    @Test
    void rejectsMalformedTamperedExpiredAndWrongKeyTokens() {
        String valid = codec.encode(position, "scope");
        for (String invalid : new String[]{"", "garbage", valid + "=", valid.substring(1), "!".repeat(87)}) assertInvalid(invalid, "scope");
        byte[] changed = Base64.getUrlDecoder().decode(valid);
        changed[20] ^= 1;
        assertInvalid(Base64.getUrlEncoder().withoutPadding().encodeToString(changed), "scope");
        var expired = new CursorCodec(new CursorProperties(TestJwt.CURSOR_KEY), Clock.offset(clock, Duration.ofDays(1)));
        assertThatThrownBy(() -> expired.decode(valid, "scope")).isInstanceOf(ApiException.class);
        var otherKey = new CursorCodec(new CursorProperties(Base64.getEncoder().encodeToString(new byte[32]).replaceFirst("A", "B")), clock);
        assertThatThrownBy(() -> otherKey.decode(valid, "scope")).isInstanceOf(ApiException.class);
    }

    private void assertInvalid(String token, String scope) {
        assertThatThrownBy(() -> codec.decode(token, scope)).isInstanceOfSatisfying(ApiException.class, error -> {
            assertThat(error.status().value()).isEqualTo(400);
            assertThat(error.code()).isEqualTo("INVALID_CURSOR");
        });
    }
}
