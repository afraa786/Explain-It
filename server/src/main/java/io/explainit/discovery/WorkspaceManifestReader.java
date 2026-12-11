package io.explainit.discovery;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WorkspaceManifestReader {

    private static final Pattern GRADLE_INCLUDE = Pattern.compile(
        "(?m)^\\s*include\\s*(?:\\(([^\\r\\n)]*)\\)|([^\\r\\n]+))"
    );
    private static final Pattern GRADLE_STRING = Pattern.compile("['\"]([^'\"]+)['\"]");
    private static final Pattern GRADLE_PROJECT_DIR = Pattern.compile(
        "project\\s*\\(\\s*['\"](:[^'\"]+)['\"]\\s*\\)\\s*\\.projectDir\\s*="
    );
    private static final Pattern SOLUTION_PROJECT = Pattern.compile(
        "(?m)^\\s*Project\\([^\\r\\n]*?\\)\\s*=\\s*\"[^\"]*\"\\s*,\\s*\"([^\"]+\\.csproj)\""
    );

    private WorkspaceManifestReader() {
    }

    static ManifestData read(ProjectMarker.Type type, String content) throws ManifestException {
        switch (type) {
            case POM_XML:
                return readPom(content);
            case PACKAGE_JSON:
                return readPackageJson(content);
            case PNPM_WORKSPACE:
                return readPnpmWorkspace(content);
            case GRADLE_SETTINGS:
                return readGradleSettings(content);
            case SOLUTION:
                return readSolution(content);
            case CSHARP_PROJECT:
                parseXml(content);
                return new ManifestData(null, new ArrayList<>(), false);
            case COMPOSER_JSON:
                parseJsonObject(content);
                return new ManifestData(null, new ArrayList<>(), false);
            default:
                return new ManifestData(null, new ArrayList<>(), false);
        }
    }

    private static ManifestData readPom(String content) throws ManifestException {
        Document document = parseXml(content);
        Element project = document.getDocumentElement();
        List<String> modules = new ArrayList<>();
        NodeList moduleContainers = project.getElementsByTagName("modules");
        for (int i = 0; i < moduleContainers.getLength(); i++) {
            NodeList children = moduleContainers.item(i).getChildNodes();
            for (int j = 0; j < children.getLength(); j++) {
                Node child = children.item(j);
                if (child instanceof Element && "module".equals(child.getNodeName())) {
                    String value = child.getTextContent().trim();
                    if (!value.isEmpty()) {
                        modules.add(value);
                    }
                }
            }
        }
        return new ManifestData(
            directChildText(project, "packaging"),
            patterns(modules, true),
            !modules.isEmpty()
        );
    }

    private static Document parseXml(String content) throws ManifestException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException exception) throws SAXException {
                    throw exception;
                }

                @Override
                public void error(SAXParseException exception) throws SAXException {
                    throw exception;
                }

                @Override
                public void fatalError(SAXParseException exception) throws SAXException {
                    throw exception;
                }
            });
            return builder.parse(new InputSource(new StringReader(content)));
        } catch (ParserConfigurationException | SAXException | IOException | RuntimeException e) {
            throw new ManifestException("Manifest syntax is invalid.");
        }
    }

    private static String directChildText(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element && name.equals(child.getNodeName())) {
                return child.getTextContent().trim();
            }
        }
        return null;
    }

    private static ManifestData readPackageJson(String content) throws ManifestException {
        Map<?, ?> object = parseJsonObject(content);
        Object workspaceValue = object.get("workspaces");
        List<String> workspacePatterns = new ArrayList<>();
        if (workspaceValue instanceof List) {
            appendStringValues((List<?>) workspaceValue, workspacePatterns);
        } else if (workspaceValue instanceof Map) {
            Object packages = ((Map<?, ?>) workspaceValue).get("packages");
            if (!(packages instanceof List)) {
                throw new ManifestException("Workspace packages must be a JSON array.");
            }
            appendStringValues((List<?>) packages, workspacePatterns);
        } else if (workspaceValue != null) {
            throw new ManifestException("Workspace declaration has an unsupported JSON shape.");
        }
        return new ManifestData(
            null,
            patterns(workspacePatterns, false),
            object.containsKey("workspaces")
        );
    }

    private static Map<?, ?> parseJsonObject(String content) throws ManifestException {
        Object parsed = new JsonParser(content).parse();
        if (!(parsed instanceof Map)) {
            throw new ManifestException("Manifest root must be a JSON object.");
        }
        return (Map<?, ?>) parsed;
    }

    private static void appendStringValues(List<?> values, List<String> target) throws ManifestException {
        for (Object value : values) {
            if (!(value instanceof String)) {
                throw new ManifestException("Workspace entries must be strings.");
            }
            target.add((String) value);
        }
    }

    private static ManifestData readPnpmWorkspace(String content) throws ManifestException {
        List<String> packagePatterns = new ArrayList<>();
        boolean inPackages = false;
        boolean foundPackages = false;
        for (String line : content.split("\\r?\\n")) {
            String trimmed = stripYamlComment(line).trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("packages:")) {
                inPackages = true;
                foundPackages = true;
                String inline = trimmed.substring("packages:".length()).trim();
                if (!inline.isEmpty()) {
                    if (!inline.startsWith("[") || !inline.endsWith("]")) {
                        throw new ManifestException("Workspace packages must be a YAML list.");
                    }
                    for (String value : splitYamlList(inline.substring(1, inline.length() - 1))) {
                        packagePatterns.add(unquoteYaml(value.trim()));
                    }
                }
                continue;
            }
            if (inPackages && trimmed.startsWith("-")) {
                String value = trimmed.substring(1).trim();
                if (value.isEmpty()) {
                    throw new ManifestException("Workspace entry is empty.");
                }
                packagePatterns.add(unquoteYaml(value));
                continue;
            }
            if (!Character.isWhitespace(line.charAt(0))) {
                inPackages = false;
            } else if (inPackages) {
                throw new ManifestException("Workspace entries must be a YAML list.");
            }
        }
        if (!foundPackages) {
            throw new ManifestException("Workspace package list is missing.");
        }
        return new ManifestData(null, patterns(packagePatterns, false), foundPackages);
    }

    private static String stripYamlComment(String line) {
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        for (int i = 0; i < line.length(); i++) {
            char current = line.charAt(i);
            if (current == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
            } else if (current == '"' && !singleQuoted
                && (i == 0 || line.charAt(i - 1) != '\\')) {
                doubleQuoted = !doubleQuoted;
            } else if (current == '#' && !singleQuoted && !doubleQuoted
                && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static List<String> splitYamlList(String value) throws ManifestException {
        List<String> values = new ArrayList<>();
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '\'' && !doubleQuoted) singleQuoted = !singleQuoted;
            else if (current == '"' && !singleQuoted
                && (i == 0 || value.charAt(i - 1) != '\\')) doubleQuoted = !doubleQuoted;
            else if (current == ',' && !singleQuoted && !doubleQuoted) {
                values.add(value.substring(start, i));
                start = i + 1;
            }
        }
        if (singleQuoted || doubleQuoted) {
            throw new ManifestException("Workspace packages contain an unterminated quoted value.");
        }
        if (start < value.length()) values.add(value.substring(start));
        if (values.stream().anyMatch(entry -> entry.trim().isEmpty())) {
            throw new ManifestException("Workspace package list contains an empty entry.");
        }
        return values;
    }

    private static String unquoteYaml(String value) throws ManifestException {
        if (value.startsWith("'") && value.endsWith("'") && value.length() >= 2) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
            return value.substring(1, value.length() - 1);
        }
        if (value.startsWith("'") || value.startsWith("\"") || value.contains(": ")) {
            throw new ManifestException("Workspace entry has invalid YAML syntax.");
        }
        return value;
    }

    private static ManifestData readGradleSettings(String content) {
        List<WorkspacePattern> patterns = new ArrayList<>();
        Matcher includes = GRADLE_INCLUDE.matcher(content);
        while (includes.find()) {
            String expression = includes.group(1) == null ? includes.group(2) : includes.group(1);
            Matcher values = GRADLE_STRING.matcher(expression);
            List<String> includedPaths = new ArrayList<>();
            boolean foundValue = false;
            while (values.find()) {
                foundValue = true;
                String value = values.group(1).replace(':', '/');
                while (value.startsWith("/")) {
                    value = value.substring(1);
                }
                includedPaths.add(values.group(1));
            }
            String residual = GRADLE_STRING.matcher(expression).replaceAll("")
                .replaceAll("[\\s,()]", "");
            if (!foundValue || !residual.isEmpty()) {
                patterns.add(new WorkspacePattern("", false, false,
                    "Dynamic Gradle includes are not supported."));
                continue;
            }
            for (String includedPath : includedPaths) {
                String value = includedPath.replace(':', '/');
                while (value.startsWith("/")) {
                    value = value.substring(1);
                }
                boolean customProjectDir = hasCustomProjectDir(content, includedPath);
                patterns.add(new WorkspacePattern(
                    value,
                    false,
                    !customProjectDir,
                    customProjectDir ? "Custom Gradle project directories are not followed." : null
                ));
            }
        }
        if (Pattern.compile("(?m)^\\s*includeBuild\\s*\\(").matcher(content).find()) {
            patterns.add(new WorkspacePattern("", false, false,
                "Gradle composite builds are not followed."));
        }
        return new ManifestData(null, patterns, !patterns.isEmpty() || content.contains("includeBuild"));
    }

    private static boolean hasCustomProjectDir(String content, String gradlePath) {
        Matcher assignments = GRADLE_PROJECT_DIR.matcher(content);
        while (assignments.find()) {
            if (gradlePath.equals(assignments.group(1))) {
                return true;
            }
        }
        return false;
    }

    private static ManifestData readSolution(String content) {
        List<String> paths = new ArrayList<>();
        Matcher projects = SOLUTION_PROJECT.matcher(content);
        while (projects.find()) {
            String projectFile = projects.group(1).replace('\\', '/');
            int slash = projectFile.lastIndexOf('/');
            paths.add(slash < 0 ? "." : projectFile.substring(0, slash));
        }
        return new ManifestData(null, patterns(paths, true), true);
    }

    private static List<WorkspacePattern> patterns(List<String> values, boolean exact) {
        List<WorkspacePattern> result = new ArrayList<>();
        for (String value : values) {
            result.add(new WorkspacePattern(value, !exact && value.startsWith("!"), true, null));
        }
        return result;
    }

    static final class ManifestData {
        private final String packaging;
        private final List<WorkspacePattern> workspacePatterns;
        private final boolean workspaceDeclared;

        private ManifestData(
            String packaging,
            List<WorkspacePattern> workspacePatterns,
            boolean workspaceDeclared
        ) {
            this.packaging = packaging;
            this.workspacePatterns = workspacePatterns;
            this.workspaceDeclared = workspaceDeclared;
        }

        String getPackaging() {
            return packaging;
        }

        List<WorkspacePattern> getWorkspacePatterns() {
            return workspacePatterns;
        }

        boolean isWorkspaceDeclared() {
            return workspaceDeclared;
        }
    }

    static final class WorkspacePattern {
        private final String value;
        private final boolean exclusion;
        private final boolean supported;
        private final String unsupportedReason;

        private WorkspacePattern(String value, boolean exclusion, boolean supported, String unsupportedReason) {
            this.value = value;
            this.exclusion = exclusion;
            this.supported = supported;
            this.unsupportedReason = unsupportedReason;
        }

        String getValue() {
            return value;
        }

        boolean isExclusion() {
            return exclusion;
        }

        boolean isSupported() {
            return supported;
        }

        String getUnsupportedReason() {
            return unsupportedReason;
        }
    }

    static final class ManifestException extends Exception {
        ManifestException(String message) {
            super(message);
        }
    }

    private static final class JsonParser {
        private final String input;
        private int index;
        private int depth;

        private JsonParser(String input) {
            this.input = input;
        }

        private Object parse() throws ManifestException {
            skipWhitespace();
            Object value = parseValue();
            skipWhitespace();
            if (index != input.length()) {
                throw malformedJson();
            }
            return value;
        }

        private Object parseValue() throws ManifestException {
            skipWhitespace();
            if (index >= input.length()) {
                throw malformedJson();
            }
            char current = input.charAt(index);
            if (current == '{') {
                return parseObject();
            }
            if (current == '[') {
                return parseArray();
            }
            if (current == '"') {
                return parseString();
            }
            if (current == 't' && consumeLiteral("true")) {
                return Boolean.TRUE;
            }
            if (current == 'f' && consumeLiteral("false")) {
                return Boolean.FALSE;
            }
            if (current == 'n' && consumeLiteral("null")) {
                return null;
            }
            if (current == '-' || Character.isDigit(current)) {
                return parseNumber();
            }
            throw malformedJson();
        }

        private Map<String, Object> parseObject() throws ManifestException {
            enterContainer();
            index++;
            Map<String, Object> object = new LinkedHashMap<>();
            skipWhitespace();
            if (consume('}')) {
                depth--;
                return object;
            }
            while (true) {
                skipWhitespace();
                if (index >= input.length() || input.charAt(index) != '"') {
                    throw malformedJson();
                }
                String key = parseString();
                skipWhitespace();
                if (!consume(':')) {
                    throw malformedJson();
                }
                object.put(key, parseValue());
                skipWhitespace();
                if (consume('}')) {
                    depth--;
                    return object;
                }
                if (!consume(',')) {
                    throw malformedJson();
                }
            }
        }

        private List<Object> parseArray() throws ManifestException {
            enterContainer();
            index++;
            List<Object> values = new ArrayList<>();
            skipWhitespace();
            if (consume(']')) {
                depth--;
                return values;
            }
            while (true) {
                values.add(parseValue());
                skipWhitespace();
                if (consume(']')) {
                    depth--;
                    return values;
                }
                if (!consume(',')) {
                    throw malformedJson();
                }
            }
        }

        private String parseString() throws ManifestException {
            if (!consume('"')) {
                throw malformedJson();
            }
            StringBuilder value = new StringBuilder();
            while (index < input.length()) {
                char current = input.charAt(index++);
                if (current == '"') {
                    return value.toString();
                }
                if (current < 0x20) {
                    throw malformedJson();
                }
                if (current == '\\') {
                    if (index >= input.length()) {
                        throw malformedJson();
                    }
                    char escaped = input.charAt(index++);
                    switch (escaped) {
                        case '"':
                        case '\\':
                        case '/':
                            value.append(escaped);
                            break;
                        case 'b':
                            value.append('\b');
                            break;
                        case 'f':
                            value.append('\f');
                            break;
                        case 'n':
                            value.append('\n');
                            break;
                        case 'r':
                            value.append('\r');
                            break;
                        case 't':
                            value.append('\t');
                            break;
                        case 'u':
                            if (index + 4 > input.length()) {
                                throw malformedJson();
                            }
                            try {
                                value.append((char) Integer.parseInt(input.substring(index, index + 4), 16));
                            } catch (NumberFormatException e) {
                                throw malformedJson();
                            }
                            index += 4;
                            break;
                        default:
                            throw malformedJson();
                    }
                } else {
                    value.append(current);
                }
            }
            throw malformedJson();
        }

        private Double parseNumber() throws ManifestException {
            int start = index;
            if (input.charAt(index) == '-') {
                index++;
            }
            consumeDigits();
            if (consume('.')) {
                consumeDigits();
            }
            if (index < input.length() && (input.charAt(index) == 'e' || input.charAt(index) == 'E')) {
                index++;
                if (index < input.length() && (input.charAt(index) == '+' || input.charAt(index) == '-')) {
                    index++;
                }
                consumeDigits();
            }
            try {
                return Double.valueOf(input.substring(start, index));
            } catch (NumberFormatException e) {
                throw malformedJson();
            }
        }

        private void consumeDigits() throws ManifestException {
            int start = index;
            while (index < input.length() && Character.isDigit(input.charAt(index))) {
                index++;
            }
            if (start == index) {
                throw malformedJson();
            }
        }

        private boolean consumeLiteral(String literal) {
            if (input.startsWith(literal, index)) {
                index += literal.length();
                return true;
            }
            return false;
        }

        private boolean consume(char expected) {
            if (index < input.length() && input.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        private void enterContainer() throws ManifestException {
            depth++;
            if (depth > 128) {
                throw malformedJson();
            }
        }

        private void skipWhitespace() {
            while (index < input.length() && Character.isWhitespace(input.charAt(index))) {
                index++;
            }
        }

        private ManifestException malformedJson() {
            return new ManifestException("Manifest syntax is invalid.");
        }
    }
}
