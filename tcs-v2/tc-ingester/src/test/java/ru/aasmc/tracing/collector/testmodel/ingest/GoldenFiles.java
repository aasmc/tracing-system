package ru.aasmc.tracing.collector.testmodel.ingest;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Золотые файлы проводного контракта: свежие байты записи сравниваются с сохранёнными, и расхождение роняет
 * сборку — изменение кодировки стартера не проходит незамеченным.
 *
 * <p>Перегенерация: запуск тестов с {@code -Dtcs.golden.regenerate=true} перезаписывает файлы в
 * {@code src/test/resources/golden} модуля; без флага содержимое только сравнивается. Принятые файлы коммитятся.
 */
public final class GoldenFiles {

    public static final String REGENERATE_PROPERTY = "tcs.golden.regenerate";

    private static final Path SOURCE_DIR = Path.of("src", "test", "resources", "golden");

    private GoldenFiles() {}

    /**
     * Проверяет свежие байты против золотого файла {@code golden/<name>.bin}, а при включённой перегенерации
     * перезаписывает файл.
     *
     * @param name имя золотой записи без расширения
     * @param actual свежие байты значения записи
     * @throws AssertionError если файла нет или байты разошлись (в сообщении — как перегенерировать)
     */
    public static void assertMatches(String name, byte[] actual) {
        if (Boolean.getBoolean(REGENERATE_PROPERTY)) {
            regenerate(name, actual);
            return;
        }
        byte[] expected = read(name);
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError("golden record " + name + " differs: the starter's encoding changed;"
                    + " re-run with -D" + REGENERATE_PROPERTY + "=true to accept it");
        }
    }

    private static byte[] read(String name) {
        try (InputStream in = GoldenFiles.class.getResourceAsStream("/golden/" + name + ".bin")) {
            if (in == null) {
                throw new AssertionError(
                        "missing golden record " + name + "; generate it with -D" + REGENERATE_PROPERTY + "=true");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void regenerate(String name, byte[] actual) {
        if (!Files.isDirectory(SOURCE_DIR)) {
            throw new IllegalStateException("golden directory " + SOURCE_DIR.toAbsolutePath()
                    + " does not exist; run the tests from the module directory");
        }
        try {
            Files.write(SOURCE_DIR.resolve(name + ".bin"), actual);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
