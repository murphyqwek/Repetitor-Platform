package tutor.assignmentservice.imports;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FipiCatalogTest {
    @Test
    void extractsAndDeduplicatesOnlyOfficialOpenVariantLinks() {
        var resources = FipiCatalog.parse("""
                <a href="https://doc.fipi.ru/ege/otkrytyy-bank-zadaniy-ege/otkrytyye-varianty-kim-ege/2026/Mat_1_ege2026.zip">Скачать</a>
                <a href="https://doc.fipi.ru/ege/otkrytyy-bank-zadaniy-ege/otkrytyye-varianty-kim-ege/2026/Mat_1_ege2026.zip">Скачать</a>
                <a href="https://doc.fipi.ru.example.org/ege/otkrytyy-bank-zadaniy-ege/otkrytyye-varianty-kim-ege/2026/file.zip">Другая ссылка</a>
                <a href="https://doc.fipi.ru/other.pdf">Другой каталог</a>
                """);
        assertThat(resources).extracting(FipiCatalog.Resource::title).containsExactly("Mat_1_ege2026.zip");
    }
}
