# LimeSurvey Java client

A Java library and command-line client for the survey and response retrieval methods in [the Postman collection](Limesurvey.postman_collection.json), with a `sync` command that copies surveys, questions and responses into Postgres. LimeSurvey's RemoteControl API uses JSON-RPC over HTTP POST, including for read-only operations.

## Requirements and build

For a complete local Docker and Java setup, see [SETUP.md](SETUP.md).

- JDK 26 or newer and Maven.
- A reachable LimeSurvey instance with RemoteControl JSON-RPC enabled, and an account with the appropriate survey permissions.
- For `sync`: a PostgreSQL server and a role allowed to create the `scio_limesurvey` schema.

```sh
mvn -B package
java -jar target/limesurvey-client-1.0.0.jar --help
```

If Maven is running with a JRE rather than a JDK, set `JAVA_HOME` to an installed JDK and add its `bin` directory to `PATH`. The build targets Java 26.

## Configuration

Set the full JSON-RPC endpoint and username in the environment. The endpoint is the URL represented by `{{host}}{{base-url}}` in the collection; a typical local URL is `http://localhost:8080/index.php/admin/remotecontrol`, but use the URL for your installation.

```sh
export LIMESURVEY_URL='http://localhost:8080/index.php/admin/remotecontrol'
export LIMESURVEY_USERNAME='your-username'
```

The CLI prompts for a password without echoing when run interactively. Alternatively, supply `LIMESURVEY_PASSWORD` through a secure environment mechanism; do not put real passwords in source files or shell history. Use HTTPS for connections across untrusted networks. Environment variables can be visible to other processes with sufficient permissions.

Token-specific commands also require `LIMESURVEY_TOKEN` in the environment. Do not put participant tokens into command-line arguments or shell history.

Each invocation authenticates with `get_session_key`, uses the returned key for the requested operation, and calls `release_session_key` on exit. Errors are reported to standard error and result in a nonzero exit status, including failures to release the session.

## Populate sample surveys

The separately invoked population tool **changes LimeSurvey**; the normal client and CLI remain read-only. With an account permitted to import, activate, and delete surveys, run:

```sh
java -cp target/limesurvey-client-1.0.0.jar populate.PopulateSurveys
```

It uses the LimeSurvey environment settings above and creates five new active sample surveys on every run, even if surveys with the same titles already exist. Each contains ten short-text questions. The tool reports the new IDs and verifies question counts and activation through API reads. The generated LSS targets LimeSurvey database format 718 and may not work on other server versions.

On failure, the tool attempts to delete only surveys it knows it created, including activated surveys; cleanup can fail. A lost import response can leave a survey whose ID is unknown. Check the reported IDs and reconcile any uncertain imports before rerunning. Existing surveys are not intentionally modified or deleted. Survey visibility and concurrent changes can limit the tool's ability to detect an unexpected reused ID.

To append five completed sample responses to each of ten existing sample surveys:

```sh
java -cp target/limesurvey-client-1.0.0.jar populate.PopulateResponses
```

Use a Java runtime at least as new as the Maven compiler release configured in `pom.xml`. This separate tool requires permission to read surveys and create responses. It selects surveys titled `Sample Population Survey 1` through `Sample Population Survey 5`, including duplicate titles from multiple creation runs. It requires exactly ten matching, active surveys, each with the ten original short-text questions, and validates all of them before adding responses. Each response contains distinct Latin text for every question. Other surveys are not intentionally modified.

Every run **appends** five responses per selected survey, even if responses already exist; the sample text can repeat across runs. Response IDs are printed as they are added. If a request fails or its result is lost, some responses may already have been added; check LimeSurvey and the reported IDs before rerunning. There is no automatic rollback.

## Delete surveys

The separate deletion tool **permanently deletes every survey visible to the account**, not just sample surveys, including their questions and responses. Back up anything needed first. Configure the LimeSurvey environment settings above and use an administrator account able to see and delete every survey:

```sh
java -cp target/limesurvey-client-1.0.0.jar populate.DeleteAllSurveys --delete-all-surveys
```

The required flag confirms the destructive operation. The tool lists the survey IDs, calls `delete_survey` for each, and checks that no surveys remain visible to the account. Visibility and delete permissions depend on the account; a restricted account cannot establish that the whole instance is empty. Surveys created concurrently are not deleted unless they were in the initial list, and will cause the final check to fail. If a request fails or its result is lost, deletion may be partial or uncertain; inspect LimeSurvey before rerunning. There is no rollback.

## Command line

All commands use `--option value` pairs. IDs must be positive integers. Unless otherwise specified, list and property commands print formatted JSON to standard output. Comma-separated `--properties` and `--fields` values are optional; omitting them requests the server defaults.

```sh
JAR=target/limesurvey-client-1.0.0.jar
java -jar "$JAR" list-surveys
java -jar "$JAR" survey-properties --survey 12345
java -jar "$JAR" language-properties --survey 12345 --language en
java -jar "$JAR" fieldmap --survey 12345
java -jar "$JAR" list-groups --survey 12345
java -jar "$JAR" group-properties --group 10 --language en
java -jar "$JAR" list-questions --survey 12345 --group 10
java -jar "$JAR" question-properties --question 20
java -jar "$JAR" summary --survey 12345
java -jar "$JAR" response-ids --survey 12345
java -jar "$JAR" export-responses --survey 12345 --format json --output responses.json
java -jar "$JAR" export-responses-by-token --survey 12345 --format csv --output responses.csv
```

- `list-surveys`: optional `--user-filter USER` and `--survey-group ID`.
- `survey-properties`: required `--survey`; optional `--properties`.
- `language-properties`: required `--survey`; optional `--properties` and `--language`.
- `fieldmap`, `list-groups`: required `--survey`; optional `--language`.
- `group-properties`, `question-properties`: required `--group` or `--question`, respectively; optional `--properties` and `--language`.
- `list-questions`: required `--survey`; optional `--group` and `--language`.
- `summary`: required `--survey`; optional `--stat` (default `all`).
- `response-ids`: required `--survey` and `LIMESURVEY_TOKEN`. LimeSurvey looks up IDs for that token; this command does not assume an empty token retrieves all responses.
- `export-responses`, `export-responses-by-token`: required `--survey`; the token variant also requires `LIMESURVEY_TOKEN`. Options are `--format` (default `json`), `--language`, `--completion` (default `all`), `--heading` (default `code`), `--response-type` (default `short`), `--fields`, and `--output`. The regular export additionally supports `--from`, `--to`, and `--additional-options` (a JSON object). Supported formats and values depend on the LimeSurvey installation.

The export result is decoded from base64 and written as raw bytes. With no `--output`, bytes go to standard output; `--output` writes or overwrites the named file. Exports can contain sensitive response data: choose a secure destination and do not send binary formats to a terminal.

## Syncing to Postgres

`sync` copies the current state of every survey on the LimeSurvey instance into Postgres: survey details, question groups, questions (including sub-questions) and responses.

```sh
export PG_URL='jdbc:postgresql://localhost:5432/mydb'
export PG_USER='your-db-user'
# PG_PASSWORD is read from the environment, or prompted for without echo in a terminal
java -jar target/limesurvey-client-1.0.0.jar sync
```

`PG_URL` must be a `jdbc:postgresql:` URL without credentials. The LimeSurvey variables above are also required.

- **Schema.** All data goes to the `scio_limesurvey` schema, defined in [schema.sql](src/main/resources/schema.sql). `sync` creates it if missing (`CREATE ... IF NOT EXISTS`), so no manual step is needed; you can also apply the file yourself with `psql -f`. Nothing outside this schema is touched, including LimeSurvey's own `lime_*` tables if they share the database. The connecting role needs permission to create the schema and its tables.
- **Tables.** `sync_run` (one row per run with status, counts and any error), `survey`, `question_group`, `question`, `response` (one row per response, with the filtered export kept as `jsonb` in `raw`) and `answer` (one row per non-empty answer: `field_code`, the matching `question_id` where it can be resolved, and `value`).
- **Current state.** Each run replaces the stored groups, questions, responses and answers of a survey inside one transaction, so repeat runs are idempotent and responses deleted in LimeSurvey disappear from the database. History is not kept, apart from `sync_run`.
- **Inactive or empty surveys** are stored with their questions and no responses.
- **Failures.** A survey that cannot be fetched or written is rolled back on its own and reported; the other surveys are still synced. The run is recorded as `partial` or `failed` and the command exits nonzero.
- **Privacy.** Participant tokens, IP addresses and referrer URLs are never stored, neither in `answer` nor in `raw`. Response answers themselves are stored, so protect the database accordingly.
- **Question matching.** Export columns such as `Q002_SQ001` or `Q002[SQ001]` are matched to questions by their codes; columns that cannot be matched keep their `field_code` with a null `question_id`.

Example queries:

```sql
SELECT s.title, count(*) AS responses
FROM scio_limesurvey.response r JOIN scio_limesurvey.survey s USING (survey_id)
GROUP BY s.title;

SELECT q.code, q.text, a.value
FROM scio_limesurvey.answer a JOIN scio_limesurvey.question q USING (question_id)
WHERE a.survey_id = 12345;
```

## Library

The library exposes named methods returning Jackson `JsonNode` for survey information and response IDs, and `byte[]` for exports. `null` selects the optional parameter defaults described by LimeSurvey. `ExportOptions` holds the documented export arguments; token exports accept a list of tokens.

```java
import java.net.URI;
import org.limesurvey.client.ExportOptions;
import org.limesurvey.client.LimeSurveyClient;

try (LimeSurveyClient client = LimeSurveyClient.connect(
        URI.create(System.getenv("LIMESURVEY_URL")),
        System.getenv("LIMESURVEY_USERNAME"),
        System.getenv("LIMESURVEY_PASSWORD"))) {
    System.out.println(client.listSurveys(null, null));
    System.out.println(client.getSurveyProperties(12345, null));
    byte[] responses = client.exportResponses(12345, "json", new ExportOptions());
    // Handle the returned bytes securely.
}
```

`connect`, retrieval methods and `close` can throw `IOException` (including `LimeSurveyException` for API errors) and `InterruptedException`. The client is intended to be used by one thread at a time; it does not automatically retry, refresh an expired session or suppress release errors.

## Manual verification

After building and configuring a permitted account, run `list-surveys`, select a survey ID from its output, and run `survey-properties`, `list-questions`, and `summary` for that survey. If the survey has responses and the account has permission, use `export-responses` to a secure file and check that its decoded format and contents are correct. To check a token-specific response, set `LIMESURVEY_TOKEN` securely and use `response-ids` or `export-responses-by-token`. A missing permission, invalid session, inaccessible survey or other server failure should produce an error rather than a success-shaped result.
