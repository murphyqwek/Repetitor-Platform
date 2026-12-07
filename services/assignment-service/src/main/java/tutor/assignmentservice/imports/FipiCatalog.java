package tutor.assignmentservice.imports;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tutor.assignmentservice.common.error.ApiException;

@Service
class FipiCatalog {
    private static final URI PAGE = URI.create("https://fipi.ru/ege/otkrytyy-bank-zadaniy-ege/otkrytyye-varianty-kim-ege");
    private static final Pattern ANCHOR = Pattern.compile("(?i)<a\\b[^>]*\\bhref\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern FILE = Pattern.compile(
            "/ege/otkrytyy-bank-zadaniy-ege/otkrytyye-varianty-kim-ege/\\d{4}/[^/]+\\.(?i:zip|pdf)");
    private static final int MAX_BYTES = 2_000_000;

    record Resource(String title, URI url) {}

    List<Resource> list() {
        try {
            var connection = (HttpURLConnection) PAGE.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(6000);
            try {
                if (connection.getResponseCode() != 200) throw unavailable();
                try (var body = connection.getInputStream()) {
                    byte[] data = body.readNBytes(MAX_BYTES + 1);
                    if (data.length > MAX_BYTES) throw unavailable();
                    var links = parse(new String(data, StandardCharsets.UTF_8));
                    if (links.isEmpty()) throw unavailable();
                    return links;
                }
            } finally {
                connection.disconnect();
            }
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    static List<Resource> parse(String html) {
        var seen = new LinkedHashSet<URI>();
        var pattern = ANCHOR.matcher(html);
        while (pattern.find()) {
            try {
                var url = PAGE.resolve(pattern.group(1).strip());
                if ("https".equals(url.getScheme()) && "doc.fipi.ru".equalsIgnoreCase(url.getHost())
                        && url.getPort() == -1 && url.getUserInfo() == null && url.getQuery() == null
                        && url.getFragment() == null && FILE.matcher(url.getPath()).matches()) {
                    seen.add(url);
                }
            } catch (IllegalArgumentException ignored) {
                // Invalid hrefs do not belong in the catalogue.
            }
        }
        var resources = new ArrayList<Resource>();
        for (URI url : seen) {
            String path = url.getPath();
            resources.add(new Resource(path.substring(path.lastIndexOf('/') + 1), url));
        }
        return List.copyOf(resources);
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "FIPI_UNAVAILABLE",
                "The official FIPI catalogue is temporarily unavailable");
    }
}
