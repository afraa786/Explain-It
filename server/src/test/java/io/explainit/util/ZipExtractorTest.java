package io.explainit.util;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ZipExtractorTest {

    @Test
    void unpacksNestedFiles() throws IOException {
        Path directory = ZipExtractor.extractZip(zip("src/", "", "src/App.java", "class App {}"));
        try {
            assertEquals("class App {}", Files.readString(directory.resolve("src/App.java")));
        } finally {
            ZipExtractor.deleteDirectory(directory);
        }
    }

    @Test
    void refusesAnEntryThatLeavesTheTemporaryFolder() throws IOException {
        String name = "escaped-" + UUID.randomUUID() + ".txt";
        Path outside = Path.of(System.getProperty("java.io.tmpdir")).resolve(name);

        assertThrows(IOException.class, () -> ZipExtractor.extractZip(zip("../" + name, "bad")));

        assertFalse(Files.exists(outside));
    }

    @Test
    void refusesTooManyEntries() {
        assertThrows(IOException.class,
            () -> ZipExtractor.extractZip(zip("a.txt", "a", "b.txt", "b"), 1, 100));
    }

    @Test
    void refusesContentThatUnpacksTooLarge() {
        assertThrows(IOException.class,
            () -> ZipExtractor.extractZip(zip("a.txt", "0123456789"), 10, 5));
    }

    /** Builds a ZIP from name and content pairs. */
    private static InputStream zip(String... pairs) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < pairs.length; i += 2) {
                out.putNextEntry(new ZipEntry(pairs[i]));
                out.write(pairs[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }
}
