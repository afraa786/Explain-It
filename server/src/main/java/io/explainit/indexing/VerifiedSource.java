package io.explainit.indexing;

import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.SensitiveFilePolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class VerifiedSource {
    private static final int MAX_FILE_BYTES = (int) FileTraversalPolicy.defaults().getMaxTextFileBytes();

    private VerifiedSource() { }

    public static String read(Path root, IndexedFile file) throws IOException {
        String relative = file.getRelativePath();
        if (relative.chars().anyMatch(Character::isISOControl) || relative.contains(":") || relative.contains("`")) {
            throw new IOException("Unsafe indexed path.");
        }
        Path path = Path.of(relative.replace('/', java.io.File.separatorChar));
        if (path.isAbsolute() || !path.normalize().equals(path) || path.startsWith("..")
            || new SensitiveFilePolicy().isSensitive(path)) throw new IOException("Unsafe indexed path.");
        Path current = root;
        for (Path part : path) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw new IOException("Symbolic link in indexed path.");
        }
        Path resolved = current.normalize();
        if (!resolved.startsWith(root) || !resolved.toRealPath().equals(resolved)
            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Indexed file is outside the project.");
        }
        if (file.getSize() > MAX_FILE_BYTES) throw new IOException("Indexed file is too large.");
        byte[] content;
        try (InputStream input = Files.newInputStream(resolved, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            content = input.readNBytes((int) file.getSize() + 1);
        }
        if (content.length > MAX_FILE_BYTES || content.length != file.getSize()
            || !sha256(content).equals(file.getHash())) throw new IOException("Indexed file has changed.");
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }
}
