# Local setup

Install Git, Docker with the Compose plugin, a JDK (not just a JRE) version 26 or newer, and Maven. Check `java -version`, `javac -version`, `mvn -version`, and `docker compose version`. If Maven uses the wrong Java, set `JAVA_HOME` to the JDK directory and add `$JAVA_HOME/bin` to `PATH`.

## Download and start the containers

```sh
git clone https://github.com/martialblog/docker-limesurvey.git
git clone https://github.com/joshjh/limesurvey_api.git
cd docker-limesurvey
```

In the Docker repository, create `compose.local.yml`:

```yaml
services:
  limesurvey:
    build: 7.0/apache
    ports:
      - "127.0.0.1:8080:8080"
    environment:
      DB_TYPE: pgsql
      DB_HOST: lime-db
      DB_PORT: 5432
      DB_NAME: limesurvey
      DB_USERNAME: limesurvey
      DB_PASSWORD: ${DB_PASSWORD:?Set DB_PASSWORD}
      ADMIN_USER: admin
      ADMIN_PASSWORD: ${ADMIN_PASSWORD:?Set ADMIN_PASSWORD}
    depends_on:
      - lime-db
    volumes:
      - lime-upload:/var/www/html/upload
      - lime-config:/var/www/html/application/config
  lime-db:
    image: postgres:17
    ports:
      - "127.0.0.1:5432:5432"
    environment:
      POSTGRES_DB: limesurvey
      POSTGRES_USER: limesurvey
      POSTGRES_PASSWORD: ${DB_PASSWORD:?Set DB_PASSWORD}
    volumes:
      - pg-data:/var/lib/postgresql/data
volumes:
  lime-upload:
  lime-config:
  pg-data:
```

In a Bash terminal, enter two new, nonempty alphanumeric passwords without echoing them; keep them secure and out of shell history:

```sh
read -rs -p 'Database password: ' DB_PASSWORD; echo
read -rs -p 'LimeSurvey admin password: ' ADMIN_PASSWORD; echo
export DB_PASSWORD ADMIN_PASSWORD
docker compose -f compose.local.yml up -d --build
docker compose -f compose.local.yml logs -f limesurvey
```

Wait for installation to finish, then press Ctrl+C to stop following the logs. Open <http://localhost:8080/index.php/admin> and sign in as `admin`. In **Configuration > Global settings > Interfaces**, enable the RemoteControl API using **JSON-RPC** and save. Keep the volumes, especially `lime-config`, to preserve configuration and encryption keys. The initial Postgres and admin credentials apply only when first creating the database; changing environment variables later does not change existing accounts. This configuration is for local use; use HTTPS and appropriate security controls for remote access.

Container environment variables in this configuration:

- **Postgres:** `POSTGRES_DB=limesurvey`, `POSTGRES_USER=limesurvey`, `POSTGRES_PASSWORD` (the database password entered above).
- **LimeSurvey:** `DB_TYPE=pgsql`, `DB_HOST=lime-db`, `DB_PORT=5432`, `DB_NAME=limesurvey`, `DB_USERNAME=limesurvey`, `DB_PASSWORD` (the same database password), `ADMIN_USER=admin`, `ADMIN_PASSWORD` (the separate admin password).

## Build and run the Java client

```sh
cd ../limesurvey_api
mvn -B package
export LIMESURVEY_URL='http://localhost:8080/index.php/admin/remotecontrol'
export LIMESURVEY_USERNAME='admin'
export PG_URL='jdbc:postgresql://localhost:5432/limesurvey'
export PG_USER='limesurvey'
java -jar target/limesurvey-client-1.0.0.jar list-surveys
java -jar target/limesurvey-client-1.0.0.jar sync
```

Java environment variables: `LIMESURVEY_URL` and `LIMESURVEY_USERNAME` are required; `LIMESURVEY_PASSWORD` can instead be entered at the no-echo prompt. For `sync`, set `PG_URL` and `PG_USER` as above; `PG_PASSWORD` can instead be entered at the no-echo prompt (use the database password). For non-interactive use, provide passwords securely in the environment. Token-specific commands additionally require `LIMESURVEY_TOKEN`. See the [README](README.md) for the other commands.
