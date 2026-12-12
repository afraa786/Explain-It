package io.explainit.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A small folder of three projects, shaped like a browser extension, a web front end and a model API. */
final class ShieldProject {
    private ShieldProject() { }

    static void write(Path root) throws IOException {
        file(root, "README.md", "<img src=\"x.png\" />\n\n# Shield\n\nWarns about **phishing** links before they are "
            + "opened.\n");
        file(root, "brower-extension/manifest.json", "{\n  \"manifest_version\": 3,\n  \"name\": \"Guard\",\n"
            + "  \"description\": \"Flags likely phishing mail\",\n  \"background\": {\n"
            + "    \"service_worker\": \"background.js\"\n  }\n}\n");
        file(root, "brower-extension/analyzer.js", "// analyzer.js\n// Scores a message by its sender and links.\n\n"
            + "export function scoreMessage(message) {\n  return message.links.length;\n}\n\n"
            + "function getDomain(address) {\n  return address.split('@')[1];\n}\n");
        file(root, "brower-extension/background.js", "import { scoreMessage } from './analyzer.js';\n\n"
            + "function checkMail(message) {\n  return scoreMessage(message);\n}\n");
        file(root, "frontend/README.md", "This is a [Next.js](https://nextjs.org) project bootstrapped with "
            + "[`create-next-app`](https://nextjs.org).\n\n## Getting Started\n\nFirst, run the development server.\n");
        file(root, "frontend/package.json", "{\n  \"scripts\": {\n    \"dev\": \"next dev\"\n  },\n"
            + "  \"dependencies\": {\n    \"next\": \"16.0.0\",\n    \"react\": \"19.0.0\"\n  }\n}\n");
        file(root, "frontend/src/scan.ts", "export const API = 'http://localhost:5000';\n\n"
            + "export async function scanUrl(url: string) {\n  return fetch(`${API}/predict`, { method: 'POST' });\n}\n");
        file(root, "models/requirements.txt", "flask\nscikit-learn\n");
        file(root, "models/app.py", "\"\"\"Serves the phishing model over HTTP.\"\"\"\nfrom flask import Flask\n"
            + "from feature import FeatureExtraction\nimport threat_intel\n\napp = Flask(__name__)\n\n\n"
            + "@app.route(\"/predict\", methods=[\"POST\"])\ndef predict():\n    intel = threat_intel.evaluate(\"u\")\n"
            + "    return FeatureExtraction(\"u\").features()\n\n\nif __name__ == \"__main__\":\n    app.run()\n");
        file(root, "models/feature.py", "# Turns a web address into numbers the model reads.\n\n"
            + "class FeatureExtraction:\n    def __init__(self, url):\n        self.url = url\n\n"
            + "    def features(self):\n        return [len(self.url)]\n\n    def uses_ip(self):\n        return 0\n");
        file(root, "models/threat_intel.py", "def evaluate(url):\n    return {\"verdict\": \"unknown\"}\n\n\n"
            + "def lookup(url):\n    return evaluate(url)\n");
        file(root, "models/urls.txt", "zebra.example\nzebra.example/login\n");
        file(root, "models/train.csv", "zebra,1\n");
        file(root, "models/dataset.json", "{\"zebra\": 1}\n");
        file(root, "models/build.log", "zebra failed\n");
    }

    static void file(Path root, String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
