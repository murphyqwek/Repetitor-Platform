package tutor.assignmentservice.imports;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

final class LarinPdf {
    private static final float SCALE = 2.2f;
    private static final Pattern TASK = Pattern.compile("^(\\d{1,2})\\.(?:\\s|$)");
    private static final Pattern ANSWER_LINE = Pattern.compile("(?iu)^ответ\\s*:");

    record Problem(int number, byte[] png, String alternative) {}
    private record Column(int page, float left, float right, List<Line> lines) {}
    private record Line(float x, float y, String text) {}
    private record Anchor(Column column, int number, int row) {}
    private record Slice(Column column, int firstLine, int lastLine) {}

    private LarinPdf() {}

    static List<Problem> extract(byte[] bytes, int variant, int count) {
        try (var pdf = Loader.loadPDF(bytes)) {
            if (pdf.isEncrypted() || pdf.getNumberOfPages() < 1 || pdf.getNumberOfPages() > 12) {
                throw LarinClient.unavailable("Unsupported Larin PDF size or permissions");
            }
            String text = new PDFTextStripper().getText(pdf).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (!text.contains("разрешается свободное копирование") || !text.contains("некоммерческих целях"))
                throw LarinClient.unavailable("The PDF lacks Larin's educational reuse notice");
            if (!Pattern.compile("вариант\\s*№\\s*" + variant + "\\b").matcher(text).find())
                throw LarinClient.unavailable("The PDF variant number does not match your selection");

            var stripper = new Coordinates();
            stripper.writeText(pdf, Writer.nullWriter());
            var columns = stripper.columns();
            var anchors = anchors(columns);
            var slices = shortTasks(anchors, count);
            var renderer = new PDFRenderer(pdf);
            renderer.setSubsamplingAllowed(true);
            var pages = new HashMap<Integer, BufferedImage>();
            var problems = new ArrayList<Problem>(count);
            for (int i = 0; i < slices.size(); i++) {
                var slice = slices.get(i);
                int page = slice.column().page();
                if (!pages.containsKey(page)) pages.put(page, renderer.renderImage(page, SCALE, ImageType.RGB));
                problems.add(render(i + 1, slice, pages.get(page)));
            }
            return List.copyOf(problems);
        } catch (IOException ex) {
            throw LarinClient.unavailable("Could not read the Larin PDF");
        }
    }

    private static List<Anchor> anchors(List<Column> columns) {
        var anchors = new ArrayList<Anchor>();
        for (var column : columns) {
            for (int row = 0; row < column.lines().size(); row++) {
                var line = column.lines().get(row);
                if (line.x() > column.left() + 50 || line.x() < column.left() + 10) continue;
                var match = TASK.matcher(line.text());
                if (match.find()) anchors.add(new Anchor(column, Integer.parseInt(match.group(1)), row));
            }
        }
        return anchors;
    }

    private static List<Slice> shortTasks(List<Anchor> anchors, int count) {
        for (int first = 0; first + count <= anchors.size(); first++) {
            if (anchors.get(first).number() != 1) continue;
            var slices = new ArrayList<Slice>(count);
            for (int i = 0; i < count; i++) {
                var start = anchors.get(first + i);
                if (start.number() != i + 1) break;
                var next = first + i + 1 < anchors.size() ? anchors.get(first + i + 1) : null;
                int end = next != null && start.column() == next.column() ? next.row() : start.column().lines().size();
                int answerRow = answerLine(start.column(), start.row(), end);
                if (answerRow < 0) break;
                slices.add(new Slice(start.column(), start.row(), answerRow));
            }
            if (slices.size() == count) return slices;
        }
        throw LarinClient.unavailable("Could not match every short-answer task to its number in the PDF");
    }

    private static int answerLine(Column column, int start, int end) {
        for (int i = start + 1; i < end; i++) {
            if (ANSWER_LINE.matcher(column.lines().get(i).text()).find()) return i;
        }
        return -1;
    }

    private static Problem render(int number, Slice slice, BufferedImage page) throws IOException {
        var column = slice.column();
        int x = Math.max(0, Math.round((column.left() + 8) * SCALE));
        int right = Math.min(page.getWidth(), Math.round((column.right() - 3) * SCALE));
        float firstY = column.lines().get(slice.firstLine()).y();
        float lastY = column.lines().get(slice.lastLine()).y();
        float top = firstY - 34;
        for (int i = slice.firstLine() - 1; i >= 0; i--) {
            var previous = column.lines().get(i);
            if (previous.y() < top) break;
            if (ANSWER_LINE.matcher(previous.text()).find()) {
                top = Math.max(top, previous.y() + 8);
                break;
            }
        }
        int y = Math.max(0, Math.round(top * SCALE));
        int bottom = Math.min(page.getHeight(), Math.round((lastY + 9) * SCALE));
        if (right <= x || bottom <= y) throw LarinClient.unavailable("Invalid task coordinates in the PDF");
        var output = new ByteArrayOutputStream();
        ImageIO.write(page.getSubimage(x, y, right - x, bottom - y), "png", output);
        var lines = column.lines().subList(slice.firstLine(), slice.lastLine());
        String alternative = String.join(" ", lines.stream().map(Line::text).toList());
        if (alternative.length() > 1600) alternative = alternative.substring(0, 1600);
        return new Problem(number, output.toByteArray(), alternative.replaceAll("[\\p{Cntrl}\\[\\]\\\\]", " "));
    }

    private static final class Coordinates extends PDFTextStripper {
        private final List<Column> columns = new ArrayList<>();
        private List<List<TextPosition>> glyphs;
        private float width;
        private float height;

        Coordinates() { setSortByPosition(true); }

        @Override
        protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            width = page.getCropBox().getWidth();
            height = page.getCropBox().getHeight();
            if (page.getRotation() != 0 || width < 200 || height < 200 || width > 1250 || height > 1250) {
                throw LarinClient.unavailable("Unsupported Larin PDF page layout");
            }
            glyphs = width > height * 1.1 ? List.of(new ArrayList<>(), new ArrayList<>()) : List.of(new ArrayList<>());
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            for (var position : positions) {
                if (position.getYDirAdj() < 27 || position.getYDirAdj() > height - 23) continue;
                float center = position.getXDirAdj() + position.getWidthDirAdj() / 2;
                int column = glyphs.size() == 2 && center >= width / 2 ? 1 : 0;
                glyphs.get(column).add(position);
            }
        }

        @Override
        protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            float columnWidth = width / glyphs.size();
            for (int i = 0; i < glyphs.size(); i++) {
                var positions = glyphs.get(i);
                positions.sort(Comparator.comparingDouble(TextPosition::getYDirAdj));
                var lines = new ArrayList<Line>();
                int start = 0;
                while (start < positions.size()) {
                    float y = positions.get(start).getYDirAdj();
                    int end = start + 1;
                    while (end < positions.size() && positions.get(end).getYDirAdj() - y <= 1.6f) end++;
                    var line = line(positions.subList(start, end), y);
                    if (!line.text().isBlank()) lines.add(line);
                    start = end;
                }
                columns.add(new Column(getCurrentPageNo() - 1, i * columnWidth, (i + 1) * columnWidth, List.copyOf(lines)));
            }
        }

        List<Column> columns() { return columns; }

        private static Line line(List<TextPosition> positions, float y) {
            positions.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            float start = positions.get(0).getXDirAdj();
            float end = start;
            var joined = new StringBuilder();
            for (var glyph : positions) {
                float x = glyph.getXDirAdj();
                if (x > end + 2.4f && !joined.isEmpty()) joined.append(' ');
                joined.append(glyph.getUnicode());
                end = Math.max(end, x + glyph.getWidthDirAdj());
            }
            return new Line(start, y, joined.toString().strip());
        }
    }
}
