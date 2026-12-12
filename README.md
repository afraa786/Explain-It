# Explain-It

A local command-line tool with two features:

1. **Scan** a folder of projects and report the languages, frameworks, databases
   and tools found, with the project and file that show each one.
2. **Chat** about those projects and their code, using a model running in
   [Ollama](https://ollama.com/download).

## Requirements

- Java 17 or newer
- Node.js 18 or newer
- Ollama, for model answers and semantic search. `scan`, `index` and answers
  read from project files work without it.

## Install

```
npm install -g @appu_chippo/explainit
explainit doctor
```

`doctor` checks Java, Ollama at `127.0.0.1:11434`, the chat model and
`nomic-embed-text`, and prints the fix command for anything missing. It installs
and downloads nothing, and neither does the package install. To get the models:

```
ollama pull llama3.1:8b
ollama pull nomic-embed-text
```

## Commands

Run these from a project root.

| Command | What it does |
| --- | --- |
| `explainit` | In a terminal: arrow-key menu for scan, index, chat and doctor |
| `explainit repl` | Interactive assistant for one project |
| `explainit --help` | List commands |
| `explainit --version` | Print the version |
| `explainit doctor` | Check the local setup |
| `explainit scan . --json` | The same technology inventory as JSON |
| `explainit chat .` | Chat about the projects in this folder |
| `explainit index .` | Index the projects in this directory (`--verbose` lists skipped files) |
| `explainit ask "How does login work?"` | Ask about the indexed project |
| `explainit scan .` | Technology inventory of every project in a folder |
| `explainit projects` | List projects from the latest scan |
| `explainit profile` | Show technology evidence from the latest scan |

The chat model defaults to `llama3.1:8b`. Set `EXPLAINIT_MODEL` to use another
local model. If the default is not installed, `explainit chat` says so, shows the
`ollama pull` command and uses another installed model.

## Chat answers

`explainit chat <folder>` answers from the files themselves. No index, model or
Ollama is needed, and every answer cites `file:line`:

- languages, technologies, frameworks, "what is this built with"
- main logic, architecture, "what does this project do": README introduction,
  core classes ranked by references, size and naming, and how they connect
- "how does indexing work", "where is validation done": classes and methods
  named after those words
- "explain ChatCommand": what it declares, uses and is used by
- entry points, run, test and build commands, dependencies
- across a folder: "what are my projects about?", "which use React?", "what do I
  know best?"

Any other question gets the best matching lines from a keyword search, or says
that nothing matched closely and shows the project's core classes. "Purpose" is
read from names and signatures only, so it is not an explanation of behaviour.

Chat needs no index and writes nothing into your project: its project map is
cached under `%LOCALAPPDATA%\explainit\<hash of the folder path>` (elsewhere,
`~/.cache/explainit`). `explainit index` still stores its index in the project's
`.explainit` folder.

If Ollama is running, a short summary by the local model may appear after an
answer. It is labelled not verified, is dropped if it names something the facts
do not, and can be ignored: typing the next question cancels it. The limit is
150 seconds (`EXPLAINIT_CHAT_TIMEOUT`). `explainit ask` still uses the model with
checked citations.

| Chat command | What it does |
| --- | --- |
| `/index` | Re-index this folder |
| `/scan` | Show the technologies found in the files |
| `/projects` | List projects and their index state |
| `/model` | Show the chat model and time limit |
| `/verbose` | Toggle timings and the full list of files not indexed |
| `/help`, `/exit` | Help, leave |

Anything starting with `/` is never sent to the model.

## Scanning large folders

`scan` looks for project roots (a folder with `pom.xml`, `build.gradle`,
`package.json`, `requirements.txt`, `pyproject.toml`, `go.mod`, `Cargo.toml`,
`*.csproj`, `*.sln`, `composer.json` or `Gemfile`) and does not look for more
projects below one; `server/` and `client/` count as part of it. Dot folders,
`node_modules`, `target`, `dist`, `build`, `vendor` and similar folders, links
and junctions are not entered.

| Option | Default | Meaning |
| --- | --- | --- |
| `--max-depth N` | 4 | Folder levels searched for projects |
| `--max-projects N` | 50 | Projects scanned at most |
| `--project-timeout SECONDS` | 30 | Time limit per project |
| `--json` | off | JSON only on standard output |

Files over 1 MB and binary files are ignored: they are not read or counted.
Each project is limited to 20,000 files; at the cap the scan of that project
stops there, its counts are partial, and it is listed under `SKIPPED`.

Progress goes to standard error. A `SKIPPED` section (`skipped` in JSON) lists projects that timed out or
failed and any limit that was reached.

## Demo

A folder with a Spring Boot API, a React app, a Go service, a Python tool and one
project with a broken `package.json`. Output is shortened.

```
> explainit scan .
TECHNOLOGY PROFILE (all projects; heuristic, not proof of proficiency)
DATABASES
  PostgreSQL - 1 project(s)
    api: pom.xml (postgresql)
FRAMEWORKS
  Gin - 1 project(s)
    gosvc: go.mod (github.com/gin-gonic/gin)
  React - 1 project(s)
    web: package.json (react)
  Spring Boot - 1 project(s)
    api: pom.xml (spring-boot-starter-web)
TESTING
  Jest - 1 project(s)
    web: package.json (jest)

> explainit index web
Index COMPLETE: 1 projects, 1 files, 1 symbols, 0 problems.
> explainit chat .
> Where is HTTP handling set up in web?
Model interpretation; verify statements against the cited source.
Inference: The HTTP handling is set up in the app. [web/src/app.ts:1-2]
> How does pytool work?
ERROR: Project pytool has no usable index. Use /index to index this folder.
```

## Limits

- Model answers only search indexed projects. `explainit index <folder>` indexes
  each project separately. A file that cannot be parsed or read is skipped and
  the index is saved as partial.
- A folder with only a `requirements.txt` is scanned but cannot be indexed, so
  `chat` can only give answers read from its files.
- A question that names a project folder is answered from that project.
  Otherwise evidence is taken from up to 12 projects, six snippets in total, so
  broad questions about all your work are answered better by `scan`.

- Source parsing is heuristic, not a compiler. Indexed languages: Java,
  JavaScript/JSX, TypeScript/TSX, Python, Go, Kotlin and C#. Other files,
  including Astro, Vue and Svelte components, are not indexed.
- There is no resolved call graph.
- Expect failed answers. In local tests `llama3.1:8b` verified about half of
  the questions asked, taking roughly 30 to 110 seconds each on the test machine.
- Answer quality and speed depend on the local model and hardware. Small models
  often fail to produce an answer that passes citation checks. When that happens
  `ask` prints evidence labelled "Unverified evidence (not an answer)" and exits
  with a non-zero status.
- Citation checks confirm that cited lines exist and that named symbols appear
  in them. They cannot prove that an explanation is correct.

## Other details

The package is MIT licensed; see [LICENSE](LICENSE). To install a local build,
run `npm pack` in the repository root, then `npm install -g` on the generated
`.tgz` file.

The npm launcher preserves the current directory. Indexes are kept in each
project's `.explainit` directory; `scan`, `projects`, and `profile` use the
current directory's `.explainit` for their shared scan cache, so run those
commands from the same directory. The earlier direct-Java CLI continues to use
the user-home scan cache; it is not automatically moved or deleted. Neither
cache nor index is stored in the npm installation directory.

If Java is missing or too old, install Java 17+ and set `JAVA_HOME` or add
`java` to `PATH`. If `explainit` is not found, add npm's global executable
directory (`npm prefix -g`, or its `bin` subdirectory on macOS/Linux) to PATH.
When `JAVA_HOME` is set, it takes precedence over PATH: correct it to the JDK
directory, or unset it using `Remove-Item Env:\JAVA_HOME` in PowerShell or
`set "JAVA_HOME="` in CMD.
If the index is missing, the REPL creates it on startup; use `/index` to
refresh it. If Ollama or the model is unavailable, run `explainit doctor` and
follow its local setup instructions.

For development, run `npm test` and `npm run build` at the repository root.
The build invokes the Maven wrapper, stages the CLI in `dist/java`, and requires
Java and Maven-wrapper dependencies. `npm pack` builds before creating the
archive; installing the archive does not run Maven.
The Maven project version in `server/pom.xml` is authoritative. After changing
it, run `npm run sync-version` to update the required npm manifest version;
the package build rejects mismatches. The CLI and Maven artifact metadata use
the same Maven version.

## Local dashboard

The React dashboard is optional and separate from the ZIP upload analyzer and
the CLI. It reads one project's last complete CLI index; it does not start
indexing, access cloud chat, or maintain question history. Search rechecks
source hashes; displayed index metadata may be stale until reindexing.

The dashboard API is disabled unless both `EXPLAINIT_DASHBOARD_PROJECT` and
`EXPLAINIT_DASHBOARD_TOKEN` are set. Use a unique random token of at least 32
characters; it is held in the browser's page memory, not browser storage. Bind
the Java server to loopback and use the local frontend only. This is not a
multi-user or hosted dashboard; do not expose its API or token publicly.

Example in separate PowerShell terminals (replace the project path):

```powershell
# From the repository root, build the unpublished CLI and index your project.
npm run build
node .\bin\explainit.js index "C:\path\to\project"

# In a second terminal:
$env:EXPLAINIT_DASHBOARD_PROJECT = "C:\path\to\project"
$env:EXPLAINIT_DASHBOARD_TOKEN = Read-Host "Enter a unique random token (32+ characters)"
Set-Location server
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--server.address=127.0.0.1"

# In a third terminal:
Set-Location client
npm ci
node .\node_modules\vite\bin\vite.js --host=localhost --port=5173 --strictPort
```

Open `http://localhost:5173`, select Dashboard, and enter the same token.
For local Q&A, start Ollama and configure `EXPLAINIT_MODEL` in the server
terminal before starting it. Questions use local inference only. The ZIP
analyzer still uses `VITE_API_URL` or its original local backend default and
uploads the selected archive to that server.

## Terminal technology profile

For direct Java development without the npm launcher, from `server`:

```powershell
.\mvnw.cmd clean test dependency:copy-dependencies "-DincludeScope=runtime" "-DoutputDirectory=target/dependency"
java -cp "target/classes;target/dependency/*" io.explainit.cli.ExplainItCli scan "C:\path\to\projects"
java -cp "target/classes;target/dependency/*" io.explainit.cli.ExplainItCli profile
```

The direct-Java CLI stores the latest usable scan under
`%USERPROFILE%\.explainit\latest-scan.json`; `profile` reads that cache without
rescanning. Legacy caches require a new scan for verified profile evidence.
If every analyzable project fails, the previous cache is preserved; a scan
with no analyzable projects saves an empty result.
Partial or failed project analyses make the profile incomplete. Detections are
heuristics, not proof of usage or proficiency: source languages are inferred
from file extensions, while framework and data detections can be based on
manifest text, configuration, or filenames. Dependency parsing is conservative:
unsupported declaration forms are omitted and the exact manifest is not retained.
Messaging and cloud categories are not independently detected.

To index projects without starting the web server:

```powershell
java -cp "target/classes;target/dependency/*" io.explainit.cli.ExplainItCli index "C:\path\to\projects"
```

Each analyzed project stores its complete index in `.explainit\code-index.sqlite`.
The index contains paths, imports, symbols, and relationships, not copies of
source files. Add `.explainit/` to the project's Git ignore rules if needed.
A later index command against the same scan root reuses unchanged files.
A malformed or unreadable file is skipped and the snapshot is saved as partial.
A run that was interrupted, crashed, hit a traversal limit or met an invalid
manifest never replaces a saved snapshot. Corrupt or incompatible stores produce
an error rather than being replaced. The interactive assistant and `ask` restore
the current project's saved index.
The source index skips binary assets and unsupported file types without treating
them as indexed source. In particular, Astro components (`.astro`), SVG, CSS,
PHP and MDX/Markdoc (`.mdoc`) are not parsed; supported neighboring source files
can still be indexed and embedded. Index output reports skipped and failed files.
Unreadable or malformed supported source makes the run partial; fix the
reported files and run `explainit index <directory>` again.
The source parsers for Java, JavaScript/JSX, TypeScript/TSX, Python, Go,
Kotlin and C# use heuristic extraction and do not support every language
construct. C/C++, Rust, PHP, HTML/CSS, Vue, Svelte and Astro are recognized
but not parsed. Other unknown types are reported as unrecognized and skipped.
Dependency manifests and configuration are used by project discovery and
technology analysis, but are not source-code index entries.

## Local model setup

By default Explain-It uses the local Ollama HTTP API; no API key or paid service
is required. Install [Ollama](https://ollama.com/download), and start it on the
default loopback address (`ollama serve` if it is not already running).
The default chat model is `llama3.1:8b`; any local GGUF instruct model that fits
your RAM or GPU can be selected. Explain-It never downloads a model. In
PowerShell:

```powershell
$model = "YOUR_LOCAL_MODEL"
ollama pull $model
$env:EXPLAINIT_MODEL = $model
explainit doctor
```

Alternatively, pass `doctor --model YOUR_LOCAL_MODEL`. A missing model is
reported with a download command. Ollama can also route cloud models through
its local API: Explain-It rejects names and model metadata indicating remote
models and accepts only local GGUF models. For an additional safeguard, disable
Ollama cloud features with `OLLAMA_NO_CLOUD=1` in the **server's environment**
or `disable_ollama_cloud` in Ollama's server configuration, then restart it.
The API does not expose whether that setting is active, so `doctor` cannot
verify it. The client trusts the local Ollama server and other local processes
not to change the selected model between validation and inference.

The client uses only `http://127.0.0.1:11434`, does not follow redirects or
use a proxy, and does not provide streaming yet. Interrupting the calling Java
thread cancels an in-flight request.

## Optional hosted chat inference

`EXPLAINIT_AI_PROVIDER` selects `local` (default), `cloud`, or `auto`. For
cloud, set `EXPLAINIT_CLOUD_BASE_URL` to a trusted HTTPS OpenAI-compatible API
base such as an endpoint ending in `/v1`, and set `EXPLAINIT_CLOUD_MODEL`.
`EXPLAINIT_CLOUD_API_KEY` is optional and, when provided, is sent as a bearer
authorization header. Do not put credentials in the URL or project files.
The configured service must support JSON-object chat completions and return
the configured model name.
The selected service may charge for requests. `explainit doctor` checks local
Ollama readiness, not cloud readiness.

Before **each** cloud request, the interactive terminal displays the destination
and exact JSON body. Type `SEND` only after reviewing it; any other response,
EOF, or a non-interactive terminal denies the request. The API key header is
not shown in the preview. The body contains the system instructions, question,
up to three recent conversation turns, and bounded retrieved source snippets
with relative paths and line numbers. It does not contain embedding vectors or
an entire repository. Indexing and semantic retrieval remain local. The
application excludes known sensitive files and blocks some recognizable
credential patterns, but cannot detect every secret embedded in source or a
question. Known configuration and manifest file types are excluded from the
code index, but configuration can also appear in source code or conversation
history. Review the entire preview and decline if anything is sensitive or
should not be sent.
Authorization still sends the configured API key to the selected service.

`cloud` never falls back to local. `auto` uses local if cloud is unconfigured
or approval is denied, and falls back after connection failures, timeouts,
rate limits, or server errors. Invalid requests, authentication failures and
malformed responses do not trigger fallback. Each answer reports its provider.
No cloud requests are made in `local` mode, no cloud retries are performed,
and requests do not follow redirects or use a proxy.

`EXPLAINIT_CLOUD_EMBEDDING_MODEL` configures the separate cloud query-embedding
API abstraction. It is not used by CLI indexing or semantic search: document
embeddings and the published index remain local, and cloud vectors cannot be
mixed with local vectors. Cloud embedding requests also require per-request
review and do not send source documents.

An optional, separately deployed beta Worker is documented in
[`cloud/worker/README.md`](cloud/worker/README.md). It is not deployed by
installing or running the CLI.

## Local embedding infrastructure

The Java embedding client is separate from the chat model. Its default is
`nomic-embed-text` with 768 dimensions; set `EXPLAINIT_EMBEDDING_MODEL` to
choose another local model. Other dimensions can be supplied through the Java
`EmbeddingConfiguration` API. Models are never downloaded automatically.
If desired, install the recommended model yourself with
`ollama pull nomic-embed-text`. Document and query inputs use
`search_document: ` and `search_query: ` respectively.

The client sends bounded batches only to loopback Ollama with truncation
disabled and validates model identity and vector contents. Embeddings can be
stored in the project's code-index database. Version 1 databases migrate
transactionally on the next successful index or embedding write; older
Explain-It versions cannot read the resulting version 2 database. Failed or
incomplete embedding publications preserve the previous generation. Indexing
generates bounded, line-referenced source chunks and reuses matching vectors.
Q&A combines lexical results with local semantic matches using reciprocal rank
fusion; similarity is not proof of an implementation claim. A model
digest is required for safe persistent reuse; if Ollama does not provide one,
reuse fails explicitly rather than assuming an unchanged model.

`explainit index <directory>` refreshes the lexical index first and reports
semantic chunks, reused and generated embeddings, and failures. Missing Ollama
or a missing embedding model skips semantic indexing without discarding the
lexical index. Retry with `explainit index --retry-embeddings <directory>`;
this refreshes the code index and returns a non-zero status if semantic
indexing fails. In the REPL, `/index` refreshes both and `/retry-embeddings`
performs the explicit retry. Opening a supported project with no saved index
starts indexing; reopening a project with an index does not regenerate vectors.
If semantic retrieval is unavailable, questions fall back to lexical search and
report the fallback. Startup and `/status` check the published semantic index
and configured local embedding model, including before the first question.

An optional smoke test uses only an already installed configured embedding model:

```powershell
cd server
$env:EXPLAINIT_EMBEDDING_MODEL = "nomic-embed-text"
.\mvnw.cmd "-Dtest=RealEmbeddingIndexSmokeIT" "-Dexplainit.realEmbeddings=true" test
.\mvnw.cmd "-Dtest=RealSemanticRetrievalSmokeIT" "-Dexplainit.realEmbeddings=true" test
```

## Interactive assistant

From a supported project **root** (not an arbitrary source subdirectory), run
`explainit` if installed. Alternatively, after building and copying
dependencies as shown above, start it directly:

```powershell
# Run from the Explain-It server directory.
$explainitServer = (Resolve-Path .).Path
Set-Location "C:\path\to\project"
java -cp "$explainitServer\target\classes;$explainitServer\target\dependency\*" io.explainit.cli.ExplainItCli
```

The assistant reports the project, saved index, and local model readiness.
Use `/index` to refresh the index, then enter questions such as
`How does authentication work?` and follow-ups such as `Where is it called?`.
The existing index command also discovers nested projects. Run `/status` to
check readiness, `/help` for commands, `/clear` to clear conversation context,
and `/exit` or `/quit` to leave. EOF also exits. For a multiline question, end
each continued line with a whitespace-separated `\`.

Up to three recent turns are kept in memory only, and are cleared on `/clear`,
index refresh, or exit. Follow-up retrieval uses prior questions as context;
only freshly retrieved snippets are accepted as evidence. The grounding,
local-model, and search limitations described below also apply to this mode.

## Ask about a project

After configuring a local model, run these from `server`:

```powershell
java -cp "target\classes;target\dependency\*" io.explainit.cli.ExplainItCli index "C:\path\to\project"
java -cp "target\classes;target\dependency\*" io.explainit.cli.ExplainItCli ask --project "C:\path\to\project" "How does authentication work?"
```

`--project` defaults to the current directory. The command restores a complete
local index and rechecks project boundaries. It searches indexed symbols,
imports, relationships, and source text lexically, and combines those results
with local embedding similarity when a complete matching generation is available.
Indexed source files must match their saved hashes. For architecture and entry-point
questions, selected manifests and unsupported entry files may also be read live;
these excerpts are not indexed and the answer includes a warning. Up to six bounded snippets are sent to
the selected model after any required approval. Citations must match a supplied path and stay within its
retrieved line range.
Semantic retrieval falls back to lexical search for projects above 1,000 indexed
files by default, 16 MiB of indexed source, or 10,000 embedding chunks. Set
`EXPLAINIT_SEMANTIC_MAX_FILES` to a positive integer to change the file limit.
Each semantic
snippet contains at most nine lines and may truncate long lines.
The combined prompt is limited to 6,000 UTF-8 bytes; older conversation turns
and lower-ranked snippets may be omitted with a warning. Ollama is asked for an
8,192-token context and at most 1,536 response tokens, which can increase memory
use. Tokenization and model-specific context limits vary, so these bounds do not
guarantee that every model or Ollama configuration will avoid truncation.
Confirmed source excerpts are checked verbatim; model interpretations are
labelled as inference and should be checked against the cited source. Invalid
responses or citations are rejected rather than displayed.

Search is bounded and may miss relevant files; reindex after adding or changing
files. The index does not include metadata manifests or a resolved call graph,
so those questions can have insufficient evidence. Citation validation cannot
prove that a model's interpretation is semantically correct. In local mode,
source snippets go only to the configured local Ollama runtime; its cloud-disabled
setting cannot be verified by Explain-It, so disable cloud features on that server as described
above. This command does not maintain a conversation history.

An opt-in real-model smoke test creates a synthetic two-file project and uses
the already installed `llama3.1:8b` model. It is excluded from normal tests and
does not download a model:

```powershell
cd server
$env:EXPLAINIT_MODEL = "llama3.1:8b"
.\mvnw.cmd "-Dtest=RealModelSmokeIT" "-Dexplainit.realOllama=true" test
```

## System Design

```
┌─────────────────────────────────────────────────────────────────┐
│                      REST API Layer                             │
│              (/analyze endpoint)                                │
└──────────────────────────┬──────────────────────────────────────┘
                           │
┌──────────────────────────▼──────────────────────────────────────┐
│              ProjectAnalysisService                             │
│                                                                  │
│  1. Run FrameworkDetector → FrameworkDetectionResult           │
│  2. Calculate ProjectSize → ProjectSizeInfo                    │
│  3. Run all analyzers → Populate metadata                      │
│  4. Generate summary → Intelligent text                        │
└──────────────────────────┬──────────────────────────────────────┘
                           │
        ┌──────────────────┼──────────────────┐
        │                  │                  │
        ▼                  ▼                  ▼
┌──────────────┐  ┌──────────────┐  ┌──────────────┐
│ Framework    │  │ Project Size │  │ Analyzer     │
│ Detector     │  │ Calculator   │  │ Pipeline     │
└──────────────┘  └──────────────┘  └──────────────┘
        │                  │                  │
        │                  │     ┌────────────┼────────────┬─────────┐
        │                  │     │            │            │         │
        ▼                  ▼     ▼            ▼            ▼         ▼
┌──────────────┐  ┌──────────────┐  ┌───────────────┐ ┌─────────┐ ┌──────┐
│ Language     │  │ Recursive    │  │ Data Layer    │ │Security │ │API   │
│ Detection    │  │ Traversal    │  │ Analyzer      │ │Analyzer │ │&     │
│              │  │              │  │ (REFACTORED)  │ │(REF)    │ │Other │
│ - Weighted   │  │ - Smart      │  │               │ │         │ │      │
│   scoring    │  │   exclusion  │  │ ✓ Database    │ │✓ Auth   │ │      │
│ - Version    │  │ - MB + count │  │ ✓ ORM         │ │✓ Encrypt│ │      │
│   detection  │  │ - File count │  │ ✓ Migrations  │ │✓ CORS   │ │      │
└──────────────┘  └──────────────┘  │ ✓ Pooling    │ │✓ Config │ │      │
                                     └───────────────┘ └─────────┘ └──────┘
```

## Multi-Framework Detection Flow

```
                    Project Root Path
                          │
                          ▼
            ┌─────────────────────────────┐
            │   FrameworkDetector         │
            └──────────────┬──────────────┘
                           │
        ┌──────────────────┼──────────────────┬─────────────┐
        │                  │                  │             │
        ▼                  ▼                  ▼             ▼
   ┌─────────┐      ┌──────────┐      ┌──────────┐   ┌───────────┐
   │Language │      │Framework │      │Build     │   │Versions   │
   │Detection│      │Detection │      │Systems   │   │Extraction │
   └─────────┘      └──────────┘      └──────────┘   └───────────┘
        │                  │                  │             │
        └──────────────────┼──────────────────┴─────────────┘
                           │
                           ▼
            ┌─────────────────────────────┐
            │FrameworkDetectionResult     │
            │                             │
            │ - Primary Language          │
            │ - Language Version          │
            │ - All Languages             │
            │ - Frameworks (HIGH conf)    │
            │ - Build System (HIGH conf)  │
            └─────────────────────────────┘
```

## Database & ORM Detection Across Languages

```
        DataLayerAnalyzer
              │
    ┌─────────┼─────────┐
    │         │         │
    ▼         ▼         ▼
 [Java]    [Python]  [Node.js]
    │         │         │
    ├─────┬───┴─┬───┬───┴────┐
    │     │     │   │        │
    ▼     ▼     ▼   ▼        ▼
  Java  Gradle Pip PyProject NPM
  pom.xml       Requirements      package.json
    │     │     │   │        │
    └─────┴─────┴───┴────────┘
            │
    ┌───────┴───────────────────┐
    │                           │
    ▼                           ▼
┌─────────────┐         ┌───────────────┐
│ Databases   │         │ ORMs & Tools  │
│             │         │               │
│✓ PostgreSQL │         │✓ JPA          │
│✓ MySQL      │         │✓ Hibernate    │
│✓ MongoDB    │         │✓ Django ORM   │
│✓ Redis      │         │✓ SQLAlchemy   │
│✓ SQLite     │         │✓ Prisma       │
│✓ Oracle     │         │✓ TypeORM      │
│✓ SQL Server │         │✓ Sequelize    │
│✓ H2         │         │✓ Mongoose     │
│             │         │               │
└─────────────┘         └───────────────┘
```

## Security Detection Across Frameworks

```
    SecurityAnalyzer
          │
    ┌─────┼─────┐
    │     │     │
    ▼     ▼     ▼
[Spring] [Python] [Node.js]
    │     │       │
    │  ┌──┴──┐    │
    │  │     │    │
    ▼  ▼     ▼    ▼
    │ Auth  REST  │
    │ Libs  Auth  │
    │       │     │
┌───┴────┬──┴─────┴────┐
│        │             │
▼        ▼             ▼
┌─────────┐    ┌──────────┐    ┌──────────┐
│Crypto   │    │Auth      │    │Network   │
│         │    │          │    │Security  │
│✓BCrypt  │    │✓Spring   │    │✓CORS     │
│✓Bounc.  │    │✓OAuth2   │    │✓Helmet   │
│✓Crypt   │    │✓JWT      │    │✓Headers  │
│         │    │✓Passport │    │✓.env     │
└─────────┘    │✓Django   │    └──────────┘
               │✓Auth0    │
               └──────────┘
```

## Request -> Response Flow

```
┌─────────────────────────────┐
│  POST /analyze              │
│  Project ZIP File           │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────┐
│ Extract & Validate Project  │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────┐
│ 1. FrameworkDetector        │
│    → Framework Detection    │
│       Result                │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────┐
│ 2. ProjectSizeCalculator    │
│    → Project Size Info      │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────┐
│ 3. Run All Analyzers        │
│    → Layer Detections       │
│    → Security Detections    │
│    → API Routes             │
│    → Config Files           │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────┐
│ Generate Summary            │
│ Combine all findings        │
└────────────┬────────────────┘
             │
             ▼
┌─────────────────────────────────────┐
│ ProjectMetadata Response            │
│                                     │
│ {                                   │
│   projectType,                      │
│   frameworkDetection {...},         │
│   projectSize {...},                │
│   dataLayerDetections [...],        │
│   securityDetections [...],         │
│   apiRoutes [...],                  │
│   summary: "...",                   │
│   ... (other fields)                │
│ }                                   │
└─────────────────────────────────────┘
```

## DetectionResult Structure

```
DetectionResult
│
├─ name: String
│  Example: "Spring Boot", "PostgreSQL", "JWT"
│
├─ type: String
│  Examples: "Framework", "Database", "ORM", "Authentication", "Encryption"
│
├─ confidence: Enum
│  Values: HIGH | MEDIUM | LOW
│
├─ reason: String (Human-readable explanation)
│  Example: "spring-boot-starter-web dependency found in pom.xml"
│
├─ evidence: List<String>
│  Examples:
│    - "Dependency: org.springframework.boot:spring-boot-starter-web:3.0.0"
│    - "File: manage.py"
│    - "Package: django"
│
└─ version: String (Optional)
   Example: "3.0.0", "3.10", "16.13.0"
```

## Confidence Scoring Rules

```
┌─────────────────────────────────────────────────┐
│         Confidence Level Determination          │
├─────────────────────────────────────────────────┤
│                                                 │
│  HIGH Confidence:                               │
│  ✓ Explicit dependency found                    │
│  ✓ Multiple signals present                     │
│  ✓ Config file with settings                    │
│  ✓ Primary detection method used                │
│                                                 │
│  MEDIUM Confidence:                             │
│  ✓ Single signal present                        │
│  ✓ Likely pattern (e.g., app.py = Flask)       │
│  ✓ Transitive dependency                       │
│                                                 │
│  LOW Confidence:                                │
│  ✓ Weak signal only                             │
│  ✓ Inference from naming                        │
│  ✓ Requires verification                        │
│                                                 │
└─────────────────────────────────────────────────┘
```

## Excluded Directories (Size Calculation)

```
ProjectRoot/
├─ .git/                    ← EXCLUDED
├─ node_modules/            ← EXCLUDED
├─ target/                  ← EXCLUDED
├─ build/                   ← EXCLUDED
├─ dist/                    ← EXCLUDED
├─ .venv/                   ← EXCLUDED
├─ venv/                    ← EXCLUDED
├─ .next/                   ← EXCLUDED
├─ __pycache__/             ← EXCLUDED
├─ .gradle/                 ← EXCLUDED
├─ .maven/                  ← EXCLUDED
├─ .m2/                     ← EXCLUDED
├─ .idea/                   ← EXCLUDED
├─ .vscode/                 ← EXCLUDED
│
├─ src/                     ← INCLUDED ✓
├─ lib/                     ← INCLUDED ✓
├─ public/                  ← INCLUDED ✓
├─ migrations/              ← INCLUDED ✓
├─ pom.xml                  ← INCLUDED ✓
├─ package.json             ← INCLUDED ✓
└─ requirements.txt         ← INCLUDED ✓
```

## Technology Support Matrix

```
┌──────────────┬──────────┬──────────┬──────────────┐
│   Feature    │   Java   │ Python   │ JavaScript/TS │
├──────────────┼──────────┼──────────┼──────────────┤
│Framework     │ Spring   │ Django   │ Express      │
│Detection     │ Quarkus  │ Flask    │ NestJS       │
│              │ Micronaut│ FastAPI  │ React        │
├──────────────┼──────────┼──────────┼──────────────┤
│Build System  │ Maven    │ Poetry   │ NPM          │
│              │ Gradle   │ Pip      │ Yarn         │
├──────────────┼──────────┼──────────┼──────────────┤
│Databases     │ All 8    │ All 8    │ All 8        │
│              │ (via dep)│ (via dep)│ (via dep)    │
├──────────────┼──────────┼──────────┼──────────────┤
│ORMs          │JPA, HIB. │Django ORM│ Prisma       │
│              │MyBatis   │SQLAlch.  │ TypeORM      │
│              │          │Tortoise  │ Sequelize    │
├──────────────┼──────────┼──────────┼──────────────┤
│Migration     │Flyway    │Alembic   │Prisma Migr.  │
│Tools         │Liquibase │Django    │TypeORM       │
├──────────────┼──────────┼──────────┼──────────────┤
│Authentication│Spring    │Django    │ Passport     │
│              │Security  │REST Auth │ JWT          │
│              │OAuth2    │PyJWT     │ Auth0        │
├──────────────┼──────────┼──────────┼──────────────┤
│Encryption    │BCrypt    │BCrypt    │ BCryptjs     │
│              │Bouncy    │Crypto    │ Helmet       │
│              │Castle    │          │              │
└──────────────┴──────────┴──────────┴──────────────┘
```

## File Size Calculation Logic

```
FOR EACH file in project:
  │
  ├─ Is file in EXCLUDED_DIR? 
  │  ├─ YES → Skip file
  │  └─ NO → Add file size to total
  │
  └─ Increment file count

CALCULATION:
  total_size_mb = (total_size_bytes / (1024 * 1024)) 
                  rounded to 2 decimal places

BENEFITS:
  ✓ No node_modules/target bloat
  ✓ Realistic source code size
  ✓ 50-70% smaller than raw directory
  ✓ Comparable across projects
```

## Summary Generation Logic

```
BuildSummary(metadata):
  │
  ├─ Add Project Type
  │   "Backend (Java)" / "Backend (Python)" / etc.
  │
  ├─ Add Frameworks (from detection)
  │   "Spring Boot, Spring Data JPA"
  │
  ├─ Add Build System
  │   "Maven" / "Pip" / "NPM"
  │
  ├─ Add Data Layer (top 2)
  │   "PostgreSQL, JPA"
  │
  ├─ Add Size Info
  │   "42.37 MB (1284 files)"
  │
  └─ Add Security (top 2)
      "Spring Security, JWT"

OUTPUT: Single, human-readable line
EXAMPLE: "Backend (Java) | Frameworks: Spring Boot, Spring Data JPA 
          | Build: Maven | Data Layer: PostgreSQL, JPA | 
          Size: 42.37 MB (1284 files) | Security: Spring Security, JWT"
```
