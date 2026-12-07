package tutor.assignmentservice.imports;

import java.util.Map;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Math100ImportsTest {
    @Test
    void parsesInlineAndLinkedTasksWithoutCatalogueText() {
        var pages = Map.of(
                "/algebra10-11/", """
                        <div class="math100-spoiler">
                          <span class="math100-spoiler-title-text">2. Тригонометрия</span>
                          <a href="/algebra10-11_2_2/">Тангенс угла</a>
                        </div>
                        """,
                "/algebra10-11_2_2/", """
                        <div class="page type-page"><div class="post-content"><table>
                          <tr><td><strong>Задача 1.</strong> Вычислите
                            <span class="math">\\(\\frac{3}{2}\\)</span>.
                            <div class="math100-spoiler">Ответ</div><p>ОТВЕТ: 1,5.</p>
                          <tr><td><a href="/detail/">Задача 2А</a>
                        </table></div></div>
                        """,
                "/detail/", """
                        <div class="page type-page"><div class="post-content">
                          <p><strong>2А.</strong> Докажите тождество.</p>
                        </div></div>
                        """);
        var items = Math100Imports.parse("2_2", url -> Jsoup.parse(pages.get(url.getPath()), url.toString()));

        assertThat(items).extracting(Math100Imports.Problem::key)
                .containsExactly("math100:algebra10-11:2_2:1", "math100:algebra10-11:2_2:2а");
        assertThat(items.get(0).statement()).isEqualTo("Вычислите `\\(\\frac{3}{2}\\)`.");
        assertThat(items.get(0).numericAnswer()).isEqualTo("1,5");
        assertThat(items.get(0).topics()).containsExactly("Тангенс угла", "Тригонометрия");
        assertThat(items.get(1).statement()).isEqualTo("Докажите тождество.");
        assertThat(items.get(1).numericAnswer()).isNull();
    }

    @Test
    void legacyImportKeepsFigureLinksAndRemovesThemeAndSource() {
        String oldStatement = """
                **Тема:** Алгебра

                Найдите значение на рисунке.

                [Источник Math100](https://math100.ru/algebra10-11_2_2/) · [Рисунок 1](https://math100.ru/figure.png)
                """.strip();
        assertThat(Math100Imports.cleanLegacyStatement(oldStatement))
                .isEqualTo("Найдите значение на рисунке.\n\n[Рисунок 1](https://math100.ru/figure.png)");
    }
}
