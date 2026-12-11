package io.explainit.util;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class SensitiveFilePolicy {

    private static final Set<String> SENSITIVE_NAMES = Set.of(
        ".npmrc",
        ".pypirc",
        ".netrc",
        ".dockerconfigjson",
        "credentials",
        "credentials.json",
        "docker-credentials.json",
        "service-account.json",
        "serviceaccount.json",
        "secrets",
        "secrets.json",
        "secrets.yml",
        "secrets.yaml",
        "terraform.tfstate",
        "terraform.tfstate.backup",
        "id_rsa",
        "id_dsa",
        "id_ecdsa",
        "id_ed25519"
    );

    private static final Set<String> SENSITIVE_EXTENSIONS = Set.of(
        "pem",
        "key",
        "p12",
        "pfx",
        "jks",
        "keystore",
        "crt",
        "cer",
        "der"
    );
    private static final Pattern SENSITIVE_NAME_PATTERN = Pattern.compile(
        "(^|[._-])(secret|secrets|credential|credentials|password|passwd|token|apikey|api-key)([._-]|$)"
    );

    public boolean isSensitive(Path relativePath) {
        if (relativePath == null || relativePath.getFileName() == null) {
            return false;
        }

        String filename = relativePath.getFileName().toString().toLowerCase(Locale.ROOT);
        String normalizedPath = relativePath.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (normalizedPath.equals(".aws/credentials")
            || normalizedPath.equals(".kube/config")
            || normalizedPath.equals(".docker/config.json")
            || normalizedPath.equals(".config/gcloud/application_default_credentials.json")) {
            return true;
        }
        if (filename.equals(".env") || filename.startsWith(".env.")) {
            return true;
        }
        if (SENSITIVE_NAMES.contains(filename)) {
            return true;
        }
        if (SENSITIVE_NAME_PATTERN.matcher(filename).find()) {
            return true;
        }

        int dot = filename.lastIndexOf('.');
        return dot >= 0 && SENSITIVE_EXTENSIONS.contains(filename.substring(dot + 1));
    }
}
