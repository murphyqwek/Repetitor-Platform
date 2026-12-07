package tutor.assignmentservice.imports;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import tutor.assignmentservice.common.error.ApiException;

import static org.assertj.core.api.Assertions.*;

class LarinClientTest {
    private static final String HTML = """
            <table><tr><td>Heading<table>
            <tr><td><span>1</span></td><td><input id=T1></td></tr>
            <tr><td>2</td><td><input id=T3></td></tr>
            </table></td></tr></table>
            <input enabled onclick="otvety();">
            """;

    @Test
    void mapsThePublishedKeyToPrintedNumbersAndDecodesItsBom() {
        var javascript = """
                function otvety() {
                    document.getElementById("T1").value = "15";
                    document.getElementById("T3").value = "−0,5";
                }
                """;
        assertThat(LarinClient.parseAnswers(HTML, LarinClient.decodeText(javascript.getBytes(StandardCharsets.UTF_16))))
                .containsExactly("15", "-0,5");
    }

    @Test
    void refusesToReadAnUnpublishedKey() {
        assertThatThrownBy(() -> LarinClient.parseAnswers(HTML.replace(" enabled ", " disabled "), ""))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("LARIN_ANSWERS_UNAVAILABLE"));
    }
}
