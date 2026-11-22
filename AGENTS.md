# AGENTS.md

Guidance for contributors and coding agents working on this project.

## Purpose and scope

A Java library and CLI that calls the LimeSurvey RemoteControl JSON-RPC API, which runs in a Docker container. [Limesurvey.postman_collection.json](Limesurvey.postman_collection.json) is the request contract: method names, positional parameter order and defaults come from it.

- **Read-only client and CLI.** Only retrieval methods are implemented: `list_surveys`, `get_survey_properties`, `get_language_properties`, `get_fieldmap`, `list_groups`, `get_group_properties`, `list_questions`, `get_question_properties`, `get_summary`, `get_response_ids`, `export_responses` and `export_responses_by_token`. The separately invoked `populate` package is an explicit exception: it imports and activates sample surveys and deletes newly created surveys on failure.
- Do not add mutation, participant, quota, site-setting or file-upload methods unless explicitly requested.
- `get_session_key` must be called first. Its key is used by every later call, and `release_session_key` runs on close.
- **The `sync` command writes to Postgres only**, into the dedicated `scio_limesurvey` schema (DDL in `src/main/resources/schema.sql`). Never create or alter objects outside that schema; the same database holds LimeSurvey's own `lime_*` tables.

## Layout and build

- Package `org.limesurvey.client` in `src/main/java`:
  - `LimeSurveyClient`: session ownership, JSON-RPC transport and the retrieval methods.
  - `ExportOptions`: optional export parameters.
  - `LimeSurveyException`: an `IOException` for HTTP, JSON-RPC and API errors.
  - `Main`: the CLI.
  - `SurveySync`: the `sync` logic. It fetches each survey's details, groups, questions and JSON response export, maps export columns to question IDs, and hands a `SurveyData` snapshot to the repository.
  - `db/` package: `DbConfig` (environment-based settings), `ResultsRepository` (JDBC writes, schema installation, run log) and `SurveyData` (plain snapshot classes).
- Maven, targeting Java 11 (`maven.compiler.release`). The shade plugin builds the executable `target/limesurvey-client-1.0.0.jar`. Runtime dependencies are Jackson and the PostgreSQL JDBC driver; HTTP uses the JDK `java.net.http` client.
- Build with `mvn -B package`. This needs a JDK, not a JRE. If `javac` is missing, point `JAVA_HOME` and `PATH` at one.
- [README.md](README.md) is the user documentation. Update it when commands, options or behavior change.

## Patterns

- **Session as a resource.** `LimeSurveyClient.connect(...)` authenticates, and the client implements `AutoCloseable`. Use try-with-resources so the session is always released.
- **Positional JSON-RPC.** Each method builds a `params` list in the collection's order, with the session key first. `null` means "use the server default".
- **Return types.** Data methods return Jackson `JsonNode`. Exports are base64-decoded to `byte[]`, so binary formats are not corrupted.
- **Request IDs.** IDs increment per client, and responses must echo the request ID.
- **Typed inputs.** IDs are `int` or `Integer`. Optional strings and lists are `null` when absent.

## Error handling and security conventions

- Fail visibly. Throw `LimeSurveyException` for non-2xx HTTP, malformed JSON, ID mismatch, JSON-RPC `error`, missing or null `result`, `status`/`error_code` failure objects, invalid base64 and an unexpected release result. Never return a success-shaped value after a failure.
- No retries, silent re-authentication or swallowed release errors. `close()` clears the session key even if the release fails. If both the operation and the cleanup fail, the CLI prints both.
- Error messages must not contain the password, session key or participant tokens. Use the `redact` helper, and never log raw request bodies or full responses.
- Credentials are not stored in source, docs or the collection:
  - `LIMESURVEY_URL` and `LIMESURVEY_USERNAME` come from the environment.
  - The password comes from `LIMESURVEY_PASSWORD` or a no-echo console prompt.
  - Tokens come from `LIMESURVEY_TOKEN`, never from command-line arguments.
- The endpoint must be HTTP(S), with a host and no embedded credentials.
- Response data can be sensitive. Write it only to stdout or to a file the user chose with `--output`.

## Database (sync) conventions

- Postgres settings come from `PG_URL` (a `jdbc:postgresql:` URL with no credentials in it), `PG_USER` and `PG_PASSWORD` (or a no-echo prompt). Never put database credentials in source, docs or chat.
- All SQL uses `PreparedStatement` with bound parameters and schema-qualified names (`scio_limesurvey.`). Never build SQL from LimeSurvey data.
- `schema.sql` must stay idempotent (`IF NOT EXISTS`); `sync` installs it on every run.
- Each survey is replaced in its own transaction (upsert the survey row, delete and re-insert its groups, questions, responses and answers), so reruns are idempotent and stale rows are removed. A failure rolls back that survey only, and the run continues. `sync_run` records the outcome (`success`, `partial`, `failed`) and the process exits nonzero unless every survey synced.
- Never store participant tokens, IP addresses or referrer URLs (`token`, `ipaddr` and `refurl` export fields are dropped from both `answer` and `raw`). Keep that list in `SurveySync` up to date if LimeSurvey adds identifying metadata.
- Error text written to `sync_run` or printed must not contain response values or SQL parameter values. `SurveySync.describe` reports `LimeSurveyException` messages (already redacted), SQLState only for SQL errors, and the class name otherwise.
- Treat the LimeSurvey error codes `ERR_NO_DATA` and `ERR_NO_RESPONSE_TABLE` as an empty result for lists and exports (via `LimeSurveyException.getErrorCode()`); all other errors fail the survey.

## CLI conventions

- Usage is `COMMAND --option value ...`. Commands use kebab-case, such as `list-surveys`, `export-responses-by-token` and `response-ids`.
- Parse strictly. Reject unknown, repeated or missing option values, non-positive IDs and empty comma-separated items, before any network call.
- JSON results are printed pretty-printed to stdout. Errors go to stderr as `Error: ...` with a nonzero exit status.
- `get_response_ids` takes a token, and no assumption is made that an empty token returns every response.

## Testing and verification

- The project owner asked for **no unit tests** for now. Do not add a test framework or test sources unless asked.
- Verify by building and exercising the CLI manually:
  - A temporary local JSON-RPC responder is acceptable for checking call order, parameter shapes, exports and error paths.
  - For `sync`, pair the responder with a throwaway Postgres container (own random password, spare local port) rather than the user's database, then remove both. Check mirroring, idempotency, rollback of a failing survey and that no token or IP data is stored.
  - Live authenticated testing against the container (typically `http://localhost:8080/index.php/admin/remotecontrol`) and the real database is done by the owner with their own credentials. Never read credentials from Docker secrets or ask for them in chat.
- Never claim live verification that did not happen.
- Never write any unit tests or other test classess unless the user explicity asked you to write it.
- No not alter any existing tests if they are failing
- run unit tests under the src/test/java patch when required in your development.  Make alterations in your code for tests that fail, but never change an existing unit test.

## Style

- Keep changes small and focused. Comment only code that needs clarification.
- Keep the `.gitignore` entry for `/target/`.
