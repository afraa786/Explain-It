package io.explainit.util;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class ZipExtractor {
    
    private static final int MAX_ENTRIES = 50_000;
    private static final long MAX_TOTAL_BYTES = 500L * 1024 * 1024;

    public static Path extractZip(InputStream inputStream) throws IOException {
        return extractZip(inputStream, MAX_ENTRIES, MAX_TOTAL_BYTES);
    }

    static Path extractZip(InputStream inputStream, int maxEntries, long maxTotalBytes) throws IOException {
        Path tempDir = Files.createTempDirectory("explainit-analysis-").toAbsolutePath().normalize();
        boolean extracted = false;
        
        try (ZipArchiveInputStream zipInput = new ZipArchiveInputStream(inputStream)) {
            ZipArchiveEntry entry;
            byte[] buffer = new byte[8192];
            int entries = 0;
            long total = 0;
            while ((entry = zipInput.getNextEntry()) != null) {
                if (++entries > maxEntries) {
                    throw new IOException("ZIP has too many entries");
                }
                // An entry name such as ../../file must not leave the temporary folder.
                Path filePath = tempDir.resolve(entry.getName()).normalize();
                if (!filePath.startsWith(tempDir)) {
                    throw new IOException("ZIP entry points outside the archive: " + entry.getName());
                }
                
                if (entry.isDirectory()) {
                    Files.createDirectories(filePath);
                    continue;
                }
                Files.createDirectories(filePath.getParent());
                try (OutputStream out = Files.newOutputStream(filePath, StandardOpenOption.CREATE_NEW)) {
                    // Count the bytes written: the sizes a ZIP declares cannot be trusted.
                    int read;
                    while ((read = zipInput.read(buffer)) != -1) {
                        total += read;
                        if (total > maxTotalBytes) {
                            throw new IOException("ZIP is too large when unpacked");
                        }
                        out.write(buffer, 0, read);
                    }
                }
            }
            extracted = true;
        } finally {
            if (!extracted) {
                deleteDirectory(tempDir);
            }
        }
        
        return tempDir;
    }
    
    public static void deleteDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        
        Files.walk(directory)
            .sorted(java.util.Comparator.reverseOrder())
            .forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    // Ignore
                }
            });
    }
}
