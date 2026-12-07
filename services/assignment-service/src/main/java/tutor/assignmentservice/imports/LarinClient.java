package tutor.assignmentservice.imports;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tutor.assignmentservice.common.error.ApiException;

@Component
class LarinClient {
    static final int MAX_PDF_BYTES = 12_000_000;
    private static final URI SITE = URI.create("https://www.alexlarin.net/");
    private static final Charset LEGACY_CHARSET = Charset.forName("windows-1251");
    private static final Pattern CATALOG_LINK = Pattern.compile(
            "(?i)href\\s*=\\s*[\"'](?:https://(?:www\\.)?alexlarin\\.net)?/?ege/(20\\d{2})/trvar(\\d{1,4})\\.html[\"']");
    private static final Pattern ANSWER_BUTTON = Pattern.compile("(?is)<input\\b[^>]*\\botvety\\s*\\(\\s*\\)[^>]*>");
    private static final Pattern DISABLED = Pattern.compile("(?i)\\bdisabled\\b");
    private static final Pattern ROW = Pattern.compile(
            "(?is)<tr\\b[^>]*>\\s*<td\\b[^>]*>((?:(?!</?tr\\b).)*?)</td>((?:(?!</?tr\\b).)*?)</tr>");
    private static final Pattern FIELD = Pattern.compile("(?i)<input\\b[^>]*\\bid\\s*=\\s*[\"']?(T\\d{1,2})\\b");
    private static final Pattern ANSWER = Pattern.compile(
            "document\\.getElementById\\([\"'](T\\d{1,2})[\"']\\)\\.value\\s*=\\s*[\"']\\s*([+\\-−]?\\d+(?:[,.]\\d+)?)\\s*[\"']");
    static final Pattern NUMBER = Pattern.compile("[+-]?\\d{1,20}(?:[,.]\\d{1,20})?");

    record Variant(int year, int number) {
        URI page() { return file("html"); }
        URI file(String suffix) { return SITE.resolve("ege/" + year + "/trvar" + number + "." + suffix); }
    }

    List<Variant> catalog() {
        var variants = new LinkedHashSet<Variant>();
        var links = CATALOG_LINK.matcher(text(SITE.resolve("index.html"), 2_000_000));
        while (links.find()) variants.add(new Variant(Integer.parseInt(links.group(1)), Integer.parseInt(links.group(2))));
        if (variants.isEmpty()) throw unavailable("Could not read the public variant list");
        return variants.stream().sorted(Comparator.comparingInt(Variant::year).thenComparingInt(Variant::number).reversed()).toList();
    }

    byte[] pdf(Variant variant) { return read(variant.file("pdf"), MAX_PDF_BYTES); }

    List<String> answers(Variant variant) {
        String html = text(variant.page(), 2_000_000);
        verifyAnswerButton(html);
        return parseAnswers(html, text(variant.file("js"), 250_000));
    }

    private static void verifyAnswerButton(String html) {
        var button = ANSWER_BUTTON.matcher(html);
        if (!button.find() || DISABLED.matcher(button.group()).find()) {
            throw new ApiException(HttpStatus.CONFLICT, "LARIN_ANSWERS_UNAVAILABLE",
                    "Larin has not enabled public answers for this variant");
        }
    }

    static List<String> parseAnswers(String html, String script) {
        verifyAnswerButton(html);
        int start = script.indexOf("function otvety()");
        if (start < 0) throw unavailable("The public answer key uses an unsupported format");
        Map<String, String> values = new LinkedHashMap<>();
        var matches = ANSWER.matcher(script.substring(start));
        while (matches.find()) values.putIfAbsent(matches.group(1), matches.group(2).replace('−', '-'));
        var rows = ROW.matcher(html);
        var answers = new ArrayList<String>();
        while (rows.find()) {
            var field = FIELD.matcher(rows.group(2));
            if (!field.find()) continue;
            String number = rows.group(1).replaceAll("<[^>]+>|&nbsp;|\\s", "");
            if (!number.matches("\\d{1,2}")) continue;
            int index = Integer.parseInt(number);
            String value = values.get(field.group(1));
            if (index != answers.size() + 1 || value == null || !NUMBER.matcher(value).matches())
                throw unavailable("The source did not return matching answers for the numbered tasks");
            answers.add(value);
        }
        if (answers.isEmpty() || answers.size() > 15) throw unavailable("The source did not return a supported answer key");
        return List.copyOf(answers);
    }

    private static String text(URI uri, int maximum) {
        return decodeText(read(uri, maximum));
    }

    static String decodeText(byte[] data) {
        if (data.length >= 2 && ((data[0] == (byte) 0xff && data[1] == (byte) 0xfe)
                || (data[0] == (byte) 0xfe && data[1] == (byte) 0xff))) {
            return new String(data, StandardCharsets.UTF_16);
        }
        if (data.length >= 3 && data[0] == (byte) 0xef && data[1] == (byte) 0xbb && data[2] == (byte) 0xbf) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        return new String(data, LEGACY_CHARSET);
    }

    private static byte[] read(URI uri, int maximum) {
        try {
            var connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent", "RepetitorPlatform-EducationalImport/1.0");
            try {
                if (connection.getResponseCode() != 200) throw unavailable("Larin returned an unsuccessful response");
                try (var input = connection.getInputStream()) {
                    byte[] data = input.readNBytes(maximum + 1);
                    if (data.length == 0 || data.length > maximum) throw unavailable("Larin document exceeds the supported size");
                    return data;
                }
            } finally {
                connection.disconnect();
            }
        } catch (IOException ex) {
            throw unavailable("The Larin site is temporarily unavailable");
        }
    }

    static ApiException unavailable(String detail) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LARIN_IMPORT_UNAVAILABLE", detail);
    }
}
