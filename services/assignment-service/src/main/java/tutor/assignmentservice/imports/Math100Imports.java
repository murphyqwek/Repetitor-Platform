package tutor.assignmentservice.imports;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.bank.AnswerType;
import tutor.assignmentservice.bank.BankDtos;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.exam.ExamCatalog;

@Service
class Math100Imports {
    static final String CODE = "MATH100";
    static final int SUBJECT = 1;
    static final URI CATALOG = URI.create("https://math100.ru/algebra10-11/");
    static final String TOPIC_CODE = "[0-9]+_[0-9]+";
    private static final String KEY_PREFIX = "math100:algebra10-11:";
    private static final Pattern KEY = Pattern.compile(KEY_PREFIX + TOPIC_CODE + ":[0-9]+[а-яё]?");
    private static final Pattern TOPIC_PATH = Pattern.compile("/algebra10-11_(" + TOPIC_CODE + ")/?");
    private static final Pattern LABEL = Pattern.compile("Задача\\s+([0-9]+[А-ЯЁ]?)\\s*[.:)]?", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern DETAIL_NUMBER = Pattern.compile("(?iu)^[0-9]+[А-ЯЁ]?\\s*[.:)]\\s*");
    private static final Pattern SECTION = Pattern.compile("(?imu)^(?:ответ|решение)\\s*(?:[:.]|$)");
    private static final Pattern ANSWER = Pattern.compile("(?imu)^ответ[ \\t]*:[ \\t]*(.+)");
    private static final Pattern NUMBER = Pattern.compile("[+-]?[0-9]+(?:[.,][0-9]+)?");
    private static final Pattern PICTURE_REFERENCE = Pattern.compile("(?iu)\\b(?:рисунк[аеу]|график\\w*)\\b", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern LEGACY_HEADER = Pattern.compile("\\A\\*\\*Тема:\\*\\* [^\\r\\n]*\\R\\R");
    private static final Pattern LEGACY_FOOTER = Pattern.compile(
            "\\R\\R\\[Источник Math100]\\(https://math100\\.ru/[^\\s)]*\\)(?:( · )|\\z)");
    private static final Pattern MARKDOWN = Pattern.compile("([\\\\`*_{}\\[\\]<>#!~|])");
    private static final Set<String> LINE_BREAKS = Set.of("br", "p", "div", "li", "tr");
    private static final int MAX_BYTES = 2_000_000;

    record Problem(String key, String statement, String numericAnswer, List<String> topics) {}

    private final ExamCatalog catalog;
    private final ObjectMapper json;

    Math100Imports(ExamCatalog catalog, ObjectMapper json) {
        this.catalog = catalog;
        this.json = json;
    }

    List<ImportCandidate.Task> fetch(String topic, Runnable beforeRequest) {
        var problems = parse(topic, url -> {
            beforeRequest.run();
            return download(url);
        });
        var topics = catalog.ensureImportTopics(SUBJECT, problems.stream().map(problem -> problem.topics().get(0))
                .distinct().sorted().toList());
        return problems.stream().map(problem -> {
            var ids = problem.topics().stream()
                    .map(name -> topics.get(name.toLowerCase(Locale.ROOT)))
                    .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
            String answer = problem.numericAnswer();
            var type = answer == null ? AnswerType.FILES : AnswerType.NUMBER;
            var correct = answer == null ? null : json.valueToTree(Map.of("acceptedAnswers", List.of(answer)));
            return new ImportCandidate.Task(problem.key(), new BankDtos.Write(SUBJECT, problem.statement(), null,
                    type, json.createObjectNode(), correct, 1, ids, Set.of(), List.of(), null));
        }).toList();
    }

    static boolean ownsKey(String key) { return KEY.matcher(key).matches(); }

    static String cleanLegacyStatement(String statement) {
        String text = LEGACY_HEADER.matcher(statement).replaceFirst("");
        return LEGACY_FOOTER.matcher(text).replaceFirst(result -> result.group(1) == null ? "" : "\n\n").strip();
    }

    static List<Problem> parse(String filter, Function<URI, Document> load) {
        var topics = new LinkedHashMap<String, List<String>>();
        for (var link : load.apply(CATALOG).select("a[href]")) {
            var uri = webLink(link.absUrl("href"));
            if (uri == null || !isMath100(uri)) continue;
            var path = TOPIC_PATH.matcher(uri.getPath());
            if (!path.matches()) continue;
            var names = new ArrayList<String>();
            names.add(link.text());
            var group = link.closest(".math100-spoiler");
            var heading = group == null ? null : group.selectFirst(".math100-spoiler-title-text");
            if (heading != null) names.add(heading.text().replaceFirst("^\\d+\\.\\s*", ""));
            topics.put(path.group(1), names);
        }
        if (topics.isEmpty()) throw unavailable("Math100 catalog has no topics");
        if (filter != null && !topics.containsKey(filter)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MATH100_TOPIC_NOT_FOUND", "Math100 topic was not found");
        }

        var problems = new LinkedHashMap<String, Problem>();
        topics.forEach((slug, names) -> {
            if (filter == null || filter.equals(slug)) parseTopic(slug, names, load, problems);
        });
        return List.copyOf(problems.values());
    }

    private static void parseTopic(String slug, List<String> topics, Function<URI, Document> load, Map<String, Problem> problems) {
        var uri = CATALOG.resolve("/algebra10-11_" + slug + "/");
        var root = content(load.apply(uri), uri);
        var iframe = root.selectFirst("iframe[src*='pdf.math100.ru/']");
        var pdf = iframe == null ? null : webLink(iframe.absUrl("src"));
        int previousSize = problems.size();
        for (var marker : root.select("td, td strong, td b, td a, td span")) {
            var label = LABEL.matcher(marker.ownText());
            if (!label.matches()) continue;
            var key = KEY_PREFIX + slug + ":" + label.group(1).toLowerCase(Locale.ROOT);
            var anchor = marker.closest("a[href]");
            var body = marker.closest("td");
            var prefix = Pattern.compile("(?iu)^Задача\\s+" + label.group(1) + "\\s*[.:)]?\\s*");
            if (anchor != null) {
                var target = webLink(anchor.absUrl("href"));
                if (target == null || !isMath100(target)) throw unavailable("Unexpected Math100 task link");
                body = content(load.apply(target), target);
                prefix = DETAIL_NUMBER;
            }
            if (problems.putIfAbsent(key, problem(body, key, topics, prefix, pdf)) != null) {
                throw unavailable("Duplicate Math100 task " + key);
            }
        }
        if (problems.size() == previousSize) throw unavailable("No Math100 tasks in topic " + slug);
    }

    private static Element content(Document document, URI uri) {
        var content = document.selectFirst(".page.type-page .post-content");
        if (content == null) throw unavailable("Math100 task content was not found at " + uri.getPath());
        return content;
    }

    private static Problem problem(Element node, String key, List<String> topics, Pattern prefix, URI pdf) {
        var raw = new StringBuilder();
        var images = new LinkedHashSet<URI>();
        render(node, raw, images);
        String body = raw.toString().lines().map(line -> SPACE.matcher(line).replaceAll(" ").strip())
                .filter(line -> !line.isEmpty()).collect(Collectors.joining("\n"));
        String statement = prefix.matcher(SECTION.split(body, 2)[0].strip()).replaceFirst("").strip();
        if (statement.isEmpty()) throw unavailable("Empty Math100 task " + key);

        String answer = null;
        var answerLines = ANSWER.matcher(body);
        while (answerLines.find()) {
            String value = answerLines.group(1).strip().replaceFirst("\\.+$", "")
                    .replace('−', '-').replace('–', '-').replace('—', '-');
            answer = NUMBER.matcher(value).matches() ? value : null;
        }
        var links = new ArrayList<String>();
        for (var image : images) links.add("[Рисунок " + (links.size() + 1) + "](<" + image.toASCIIString() + ">)");
        if (pdf != null && PICTURE_REFERENCE.matcher(statement).find()) {
            links.add("[PDF темы с рисунками](<" + pdf.toASCIIString() + ">)");
        }
        if (!links.isEmpty()) statement += "\n\n" + String.join(" · ", links);
        return new Problem(key, statement, answer, topics);
    }

    private static void render(Node node, StringBuilder text, Set<URI> images) {
        if (node instanceof TextNode value) {
            String inline = SPACE.matcher(value.getWholeText()).replaceAll(" ");
            text.append(MARKDOWN.matcher(inline).replaceAll("\\\\$1"));
        } else if (node instanceof Element element) {
            String tag = element.normalName();
            if (Set.of("script", "style", "iframe").contains(tag)) return;
            if (element.hasClass("math")) {
                text.append('`').append(element.text()).append('`');
                return;
            }
            if (tag.equals("img")) {
                var image = webLink(element.absUrl(element.hasAttr("data-src") ? "data-src" : "src"));
                if (image != null) images.add(image);
                return;
            }
            if (LINE_BREAKS.contains(tag)) text.append('\n');
            for (var child : element.childNodes()) render(child, text, images);
            if (LINE_BREAKS.contains(tag)) text.append('\n');
        }
    }

    private static Document download(URI uri) {
        try {
            Thread.sleep(500);
            URI current = uri;
            for (int attempt = 0; attempt < 4; attempt++) {
                if (!isMath100(current)) break;
                var response = Jsoup.connect(current.toString()).userAgent("RepetitorPlatform/1.0")
                        .timeout(12_000).maxBodySize(MAX_BYTES + 1).followRedirects(false).execute();
                if (response.statusCode() >= 300 && response.statusCode() < 400 && response.hasHeader("Location")) {
                    current = current.resolve(response.header("Location"));
                    continue;
                }
                byte[] html = response.bodyAsBytes();
                if (response.statusCode() == 200 && html.length <= MAX_BYTES) {
                    return Jsoup.parse(new ByteArrayInputStream(html), response.charset(), current.toString());
                }
                break;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            throw unavailable("Could not load Math100 page " + uri.getPath());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        throw unavailable("Could not load Math100 page " + uri.getPath());
    }

    private static URI webLink(String href) {
        try {
            var uri = URI.create(href);
            return uri.getHost() != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) ? uri : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isMath100(URI uri) {
        return "https".equals(uri.getScheme()) && "math100.ru".equalsIgnoreCase(uri.getHost())
                && uri.getPort() == -1 && uri.getUserInfo() == null;
    }

    private static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MATH100_IMPORT_FAILED", message);
    }
}
