# groovybase

Versioned Groovy scripts that run **after** a Spring Boot application has fully started, with access to
the whole `ApplicationContext`. Think of it as "Liquibase for a running application": the same ideas
(ordered scripts, a changelog table, checksums, a cluster lock), applied to work that cannot be done
during a database migration.

- [Concept](#concept)
- [Getting started](#getting-started)
- [Scripts](#scripts)
- [What gets executed](#what-gets-executed)
- [Writing idempotent scripts](#writing-idempotent-scripts)
- [Transactions](#transactions)
- [Running in a cluster](#running-in-a-cluster)
- [Waiting for dependencies](#waiting-for-dependencies)
- [Readiness and health](#readiness-and-health)
- [Modes: auto, run-once, off](#modes-auto-run-once-off)
- [Configuration reference](#configuration-reference)
- [Security](#security)
- [Testing your application](#testing-your-application)
- [Extending](#extending)
- [Limitations](#limitations)
- [Building](#building)
- [License](#license)

## Concept

Liquibase (or Flyway) runs while the application context is still being built. That is the right
moment to change the schema, and the wrong moment for anything that needs the application itself:
calling a service bean, loading reference data through the domain layer, registering something in
another system, configuring an integration that is only reachable once the application is up.

groovybase fills that gap:

| | Liquibase | groovybase |
|---|---|---|
| Runs | during context startup, before the application exists | after `ApplicationReadyEvent`, when all beans are ready |
| A change is | SQL / a changeset | a Groovy script with access to `ctx`, `jdbc`, `env`, ... |
| Can call application beans | no | yes |
| Waits for external systems | no | yes, configurable dependency checks with backoff |
| Order | changelog order | version in the file name (numeric) |
| Record of executed changes | `DATABASECHANGELOG` | `GB_CHANGELOG` |
| Checksum of executed changes | validated | validated (`fail` or `warn`) |
| Cluster lock | `DATABASECHANGELOGLOCK`, no expiry | `GB_LOCK`, heartbeat and expiry |
| Failed change | startup fails | recorded as `FAILED`, retried on the next start |
| Rollback | supported | not supported |

Use Liquibase for the schema and groovybase for what comes after it. They do not replace each other.

## Getting started

Requirements: Java 21, Spring Boot 4.1, a JDBC `DataSource`.

```xml
<dependency>
    <groupId>io.github.janzanda</groupId>
    <artifactId>groovybase-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

Put a script on the classpath, `src/main/resources/groovybase/V001__init-roles.groovy`:

```groovy
import com.example.RoleService

def roles = ctx.getBean(RoleService)

['ADMIN', 'EDITOR', 'READER'].each { name ->
    if (!roles.exists(name)) {
        roles.create(name)
        log.info('Created role {}', name)
    }
}
```

That is all. On the next start the application becomes ready only after the script has run; on every
later start it is skipped. The two tables groovybase needs are created automatically.

A complete, tested sample (a bean lookup plus writes through `jdbc`) is in
[`groovybase-spring-boot-starter/src/test/resources/groovybase`](groovybase-spring-boot-starter/src/test/resources/groovybase).

## Scripts

### Location

Scripts are loaded from `classpath*:/groovybase/*.groovy` (property `groovybase.locations`, a list of
Spring resource patterns). Scripts on the classpath are part of the application artifact; nothing else
is loaded unless you configure it. See [Security](#security) for the optional external directory.

### Naming

| Kind | File name | Example |
|---|---|---|
| Versioned | `V<version>__<description>.groovy` | `V001__init-roles.groovy`, `V2.1__load-countries.groovy` |
| Repeatable | `R__<description>.groovy` | `R__refresh-permissions.groovy` |

- The version consists of numeric segments separated by `.` or `_`. Versions are compared
  **numerically, segment by segment**, never alphabetically: `V2` runs before `V10`, `V1.9` before
  `V1.10`.
- Leading zeros and trailing zero segments are insignificant: `V1`, `V001` and `V1.0` are the same
  version.
- Two scripts with the same version (or two repeatable scripts with the same description) are an
  error and the application **does not start**.
- A `.groovy` file in a script location that does not follow the convention is also an error at
  startup, so a typo such as `V1_init.groovy` cannot make a script silently disappear.
- The description is free text of up to 190 characters.

The identity of a versioned script is its version. Renaming the description of an executed script is
allowed; changing its version makes it a new script.

### Variables available in a script

| Variable | Type | Meaning |
|---|---|---|
| `ctx` | `ApplicationContext` | The application context: `ctx.getBean(MyService)` |
| `log` | `org.slf4j.Logger` | Logger named `groovybase.script.<file name without extension>` |
| `env` | `Environment` | `env.getProperty('app.tenant')` |
| `jdbc` | `JdbcTemplate` | The application's `JdbcTemplate` |
| `tx` | `TransactionTemplate` | For scripts that manage transactions themselves |
| `scriptName` | `String` | File name of the script |

Scripts are compiled against the application class loader, so they can `import` any class of the
application. Each script runs in a Groovy engine of its own; scripts do not share variables.

Script files are read as UTF-8.

## What gets executed

groovybase keeps one row per script in the changelog table (`GB_CHANGELOG`):

| Column | Meaning |
|---|---|
| `SCRIPT_ID` | Identity: `V:<normalized version>` or `R:<description>` (primary key) |
| `SCRIPT_TYPE` | `VERSIONED` or `REPEATABLE` |
| `SCRIPT_VERSION` | Version as written in the file name |
| `DESCRIPTION`, `FILE_NAME` | From the file name at the time of the last execution |
| `CHECKSUM` | SHA-256 of the normalized content that was executed |
| `STATUS` | `SUCCESS` or `FAILED` |
| `EXECUTED_AT`, `DURATION_MS` | Start and duration of the last execution |
| `ERROR_MESSAGE` | Error of a failed execution (at most 2000 characters) |
| `EXECUTED_BY` | Host name and instance id |
| `EXEC_COUNT` | Number of executions so far, including failed ones |

On every run the scripts are compared with the changelog:

| Script | Changelog | Result |
|---|---|---|
| any | no entry | executed |
| any | `FAILED` | executed again, whether or not it was changed |
| versioned | `SUCCESS`, same checksum | skipped |
| versioned | `SUCCESS`, different checksum | error (`groovybase.checksum-mismatch=fail`, default) or a warning (`warn`); never executed again |
| repeatable | `SUCCESS`, same checksum | skipped |
| repeatable | `SUCCESS`, different checksum | executed again |

Order: versioned scripts by version, then repeatable scripts by description.

Further rules:

- **Fail-fast.** When a script fails, the remaining scripts are not started.
- **Checksum.** The checksum ignores a byte order mark, the kind of line endings (CRLF/LF) and
  trailing blank lines. Every other change counts.
- **Out of order.** A new script with a lower version than an already executed one (a `V002` added
  after `V003` ran) is executed, with a warning in the log. This matches Liquibase, not Flyway.
- **Removed scripts.** A changelog entry whose script no longer exists is reported at `INFO` level
  and otherwise ignored.
- **`checksum-mismatch=warn`** keeps the changelog as it is: it still records the checksum that was
  really executed, so the warning is repeated on every start.

## Writing idempotent scripts

**A script must be safe to run more than once.** A script whose execution failed is run again on the
next start, and it may already have done part of its work:

- A script that runs in a transaction is rolled back when it fails, but only its database work on the
  application's data source. Calls to other systems, messages sent, files written are not undone.
- A script that runs without a transaction keeps everything it did before the failure.
- A script without a transaction may even be recorded as failed although it completed, if writing
  the record itself failed (for example the database went away at that moment).
- In a cluster, a script can in the worst case be started by a second instance if the first one
  stopped renewing the lock for longer than `groovybase.lock-ttl` (see
  [Running in a cluster](#running-in-a-cluster)).

In practice:

```groovy
// check before you create
if (jdbc.queryForObject('SELECT COUNT(*) FROM app_role WHERE name = ?', Integer, 'ADMIN') == 0) {
    jdbc.update('INSERT INTO app_role (name) VALUES (?)', 'ADMIN')
}

// prefer "ensure" operations of your services over "create"
ctx.getBean(TenantService).ensureTenant('acme')

// make remote calls repeatable (PUT with a fixed id rather than POST)
```

Repeatable scripts are executed again after every change, so they must be idempotent by nature.

## Transactions

By default every script runs in **its own transaction** of the application's
`PlatformTransactionManager`. The changelog record of a successful script is written in that same
transaction, so the work of the script and its record commit together or not at all. Work done
through JPA repositories, `@Transactional` services and `jdbc` all takes part in it.

A script that calls external services, or that wants to commit in batches, should run without a
transaction. Either switch it off globally (`groovybase.transactional=false`) or per script, with a
directive in the header of the script:

```groovy
// groovybase: transactional=false

customers.each { batch ->
    tx.executeWithoutResult { importer.importBatch(batch) }   // one transaction per batch
}
```

The directive must be placed before the first line of code. `// groovybase: transactional=true` does
the opposite when the global default is `false`. An unknown directive is an error at startup.

Notes:

- The transaction manager must manage the data source that holds the changelog table. With a single
  data source (plain JDBC or JPA) this is always the case.
- If the application has no single `PlatformTransactionManager` bean, scripts use plain JDBC
  transactions on the data source.
- groovybase needs two connections from the pool at the same time: one for the running script and
  one for the lock heartbeat.

## Running in a cluster

Scripts run in **one instance at a time**. Before executing anything an instance takes a lock, which
is a single row in the lock table (`GB_LOCK`):

- Taking the lock is one atomic `UPDATE` that succeeds only if the row is free or expired.
- While the lock is held, a heartbeat renews it three times per `groovybase.lock-ttl` (60 s by
  default).
- Other instances wait for up to `groovybase.lock-timeout` (5 minutes by default). When they get the
  lock they read the changelog again and skip everything the first instance did.
- The lock is released when the run ends, successfully or not.
- If an instance dies while holding the lock, the lock expires after `lock-ttl` and another instance
  takes it over. Expiration uses the clock of the database, not the clocks of the instances.
- Before every script the holder checks that the lock is still its own. If the lock was lost, the
  remaining scripts are not started. A script that is already running cannot be interrupted.

Nothing depends on Kubernetes; the same mechanism works for a single Docker container.

**Why not ShedLock?** ShedLock is designed for scheduled tasks: when the lock is taken, the task is
skipped. groovybase needs the opposite, to wait for the lock and then re-check what is left to do, so
the waiting loop would have to be written around ShedLock anyway. ShedLock also does not create its
table and would add a dependency for what is one conditional `UPDATE` plus a heartbeat. The lock is
behind the `MigrationLock` interface, so it can be replaced.

## Waiting for dependencies

Scripts often need other systems. Before taking the lock, groovybase waits until all configured
dependencies are available:

```yaml
groovybase:
  dependencies-timeout: 5m          # total time to wait for all of them
  dependencies-on-timeout: fail     # or: skip
  dependencies:
    - type: http
      name: identity-service
      url: http://identity:8080/actuator/health/readiness
      expected-status: 200          # default
      timeout: 5s                   # of one attempt, default
      retry:
        initial-interval: 1s        # default
        multiplier: 2.0             # default
        max-interval: 30s           # default
    - type: tcp
      host: rabbitmq
      port: 5672
```

- `http` sends a `GET` and compares the status code. Redirects are not followed.
- `tcp` checks that the port accepts a connection.
- Each dependency is retried with its own exponential backoff. A dependency that was available once
  is not checked again.
- `dependencies-on-timeout: fail` (default) fails the run. `skip` executes **no script in this
  start**; the application starts normally and the scripts are tried again on the next start.

Your own checks are beans:

```java
@Bean
DependencyCheck warehouseIsReady(WarehouseClient client) {
    return new DependencyCheck() {
        public String name() { return "warehouse"; }
        public DependencyStatus check() {
            return client.ping() ? DependencyStatus.up() : DependencyStatus.down("no pong");
        }
    };
}
```

A check performs one attempt and must return in bounded time; an exception counts as "not available".

## Readiness and health

With `groovybase.block-readiness=true` (default) the application reports
`ReadinessState.REFUSING_TRAFFIC` until the scripts have finished, and `ACCEPTING_TRAFFIC` afterwards.
With Kubernetes probes enabled (`management.endpoint.health.probes.enabled=true`) this means
`/actuator/health/readiness` answers 503 while scripts run, so no traffic is routed to the pod.
Liveness is not affected.

With `block-readiness=false` the scripts run on a background thread and the application is ready
immediately.

When a run fails, `groovybase.fail-action` decides:

| `fail-action` | Effect |
|---|---|
| `exit` (default) | The application is shut down with `System.exit` and a non-zero exit code (see [exit codes](#exit-codes)). In Kubernetes the pod restarts and the failed script is retried. |
| `stay-unready` | The application keeps running but stays (or becomes) `REFUSING_TRAFFIC`. Useful when you want to inspect it. |
| `exception` | A `GroovyBaseFailedException` is thrown and the application **fails to start**, the way it does when a Liquibase migration fails: the context is closed and `SpringApplication.run` throws the exception. A standard `main` then ends with the same exit code as `exit`. |
| `error` | Like `exception`, but a `GroovyBaseFailedError` (a `java.lang.Error`) is thrown, which code that catches `Exception` does not intercept. `SpringApplication.run` reports it wrapped in an `IllegalStateException`. |

Both throwables carry the failed run (`result()`), the original error as their cause and the exit code.
They are thrown in the thread that started the run. When that is not the startup of the application,
the application survives and stays not ready, as with `stay-unready`:

- with a custom `trigger-event`, the code that published the event receives the throwable;
- with `block-readiness=false`, it ends the background thread `groovybase-runner`.

If Spring Boot Actuator is present, a health indicator named `groovybase` is registered:

| State | Status | Details |
|---|---|---|
| scripts not started yet / running | `OUT_OF_SERVICE` when readiness is blocked, otherwise `UP` | `state: pending` / `running`, `currentScript` |
| finished | `UP` | `state: ok`, `executedScripts`, `plannedScripts` |
| skipped (dependencies not available, `skip`) | `UP` | `state: skipped`, `message` |
| failed | `DOWN` | `state: failed`, `failure`, `failedScript`, `message` |

Disable it with `management.health.groovybase.enabled=false`.

By default the scripts start on `ApplicationReadyEvent`. `groovybase.trigger-event` can name another
event class (any class, it does not have to extend `ApplicationEvent`); the scripts then start when
the application publishes that event, once per application.

## Modes: auto, run-once, off

| `groovybase.mode` | Behaviour |
|---|---|
| `auto` (default) | Scripts run inside the application after it has started. |
| `run-once` | The application starts **without a web server**, runs the scripts and the JVM exits with an exit code. |
| `off` | Nothing runs. Same as `groovybase.enabled=false`. |

### auto

Every replica runs the scripts on startup; the lock makes sure only one of them does the work, and the
readiness handling keeps traffic away until it is done. This needs no extra deployment objects and is
the recommended setup.

### run-once

The same image can be started as a one-off job:

```
java -jar app.jar --groovybase.mode=run-once
```

The mode can also come from the environment (`GROOVYBASE_MODE=run-once`) or from a profile-specific
configuration file. In this mode:

- `spring.main.web-application-type` is forced to `none`, no port is opened;
- the rest of the application context starts as usual, including Liquibase, schedulers and message
  listeners. Switch those off with a profile if a job must not run them;
- dependencies are awaited, the lock is taken and the scripts run exactly once;
- `fail-action`, `block-readiness` and `trigger-event` are ignored;
- the JVM exits.

#### Exit codes

| Code | Meaning |
|---|---|
| 0 | Success. Also when the run was skipped because of `dependencies-on-timeout=skip`. |
| 1 | A script failed. |
| 2 | An already executed versioned script was modified. |
| 3 | Dependencies did not become available in time. |
| 4 | The lock was held by another instance for the whole `lock-timeout`. |
| 5 | The lock was lost while scripts were running. |
| 6 | Another error, for example the database being unreachable. |

`fail-action=exit`, `exception` and `error` in mode `auto` use the same codes.

#### Kubernetes Job

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: my-app-scripts
spec:
  backoffLimit: 3
  template:
    spec:
      restartPolicy: Never
      containers:
        - name: scripts
          image: registry.example.com/my-app:1.4.0
          args: ["--groovybase.mode=run-once"]
          envFrom:
            - secretRef:
                name: my-app-db
```

As a Helm hook (the job runs after the release has been installed or upgraded):

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: {{ .Release.Name }}-scripts
  annotations:
    "helm.sh/hook": post-install,post-upgrade
    "helm.sh/hook-weight": "0"
    "helm.sh/hook-delete-policy": before-hook-creation,hook-succeeded
spec:
  backoffLimit: 3
  template:
    spec:
      restartPolicy: Never
      containers:
        - name: scripts
          image: "{{ .Values.image.repository }}:{{ .Values.image.tag }}"
          args: ["--groovybase.mode=run-once"]
```

When a job is responsible for the scripts, the application pods can run with `groovybase.mode=off`.
Leaving them on `auto` is also safe: they wait for the lock and find nothing to do. Keep in mind that
with `mode=off` the pods do not wait for the job; if they must not serve traffic before the scripts
have run, use mode `auto`.

#### Docker Compose

```yaml
services:
  app:
    image: registry.example.com/my-app:1.4.0
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/app
    depends_on: [db]
  db:
    image: postgres:17
```

```
docker compose run --rm app --groovybase.mode=run-once
echo $?    # exit code of the scripts
```

A single container in mode `auto` works as well; there the lock is simply never contended.

## Configuration reference

All properties have the prefix `groovybase`. They are validated at startup and described in the
configuration metadata, so IDEs offer completion.

| Property | Default | Description |
|---|---|---|
| `enabled` | `true` | Master switch. |
| `mode` | `auto` | `auto`, `run-once` or `off`. |
| `locations` | `classpath*:/groovybase/*.groovy` | Resource patterns the scripts are loaded from. |
| `external-dir` | *(empty)* | Directory with additional `*.groovy` scripts. Disabled when empty. See [Security](#security). |
| `table` | `GB_CHANGELOG` | Changelog table. A plain identifier, optionally `SCHEMA.TABLE`. |
| `lock-table` | `GB_LOCK` | Lock table. |
| `lock-timeout` | `5m` | How long to wait for the lock held by another instance. |
| `lock-ttl` | `60s` | After this time without renewal a lock may be taken over. At least 3 s. |
| `checksum-mismatch` | `fail` | `fail` or `warn` when an executed versioned script was modified. |
| `transactional` | `true` | Whether scripts run in a transaction unless they say otherwise. |
| `block-readiness` | `true` | Refuse traffic until the scripts have finished. |
| `fail-action` | `exit` | `exit`, `stay-unready`, `exception` or `error` when a run fails in mode `auto`. |
| `trigger-event` | `org.springframework.boot.context.event.ApplicationReadyEvent` | Event class that starts the scripts in mode `auto`. |
| `dependencies[]` | *(none)* | Dependencies to wait for, see below. |
| `dependencies-timeout` | `5m` | Total time to wait for all dependencies. |
| `dependencies-on-timeout` | `fail` | `fail`, or `skip` the scripts until the next start. |

One entry of `dependencies[]`:

| Property | Default | Description |
|---|---|---|
| `type` | *(required)* | `http` or `tcp`. |
| `name` | URL or `host:port` | Name used in log messages. |
| `url` | | Absolute `http(s)` URL (type `http`). |
| `expected-status` | `200` | Status that means "available" (type `http`). |
| `host`, `port` | | Address (type `tcp`). |
| `timeout` | `5s` | Timeout of one attempt. |
| `retry.initial-interval` | `1s` | Pause after the first failed attempt. |
| `retry.multiplier` | `2.0` | Factor applied after every further failed attempt. |
| `retry.max-interval` | `30s` | Longest pause. |

Related: `management.health.groovybase.enabled` (default `true`).

## Security

Scripts run with the full privileges of the application: they can reach every bean, every secret in
the environment and the database. Treat them like application code.

- **Scripts come from the classpath only.** By default nothing outside the application artifact is
  loaded or executed.
- **The external directory is off by default** (`groovybase.external-dir` is empty). If you set it,
  every `*.groovy` file in that directory is executed inside the application. **Anyone who can write
  to that directory can run arbitrary code with the application's privileges** - that is remote code
  execution by design. Only enable it for a read-only mount whose content you control as strictly as
  the application image, and never point it at a directory that is writable by the application, by
  other containers or by users. groovybase logs a warning at startup whenever it is enabled. A script
  in the external directory cannot replace a bundled script: a duplicate version stops the startup.
- **No HTTP endpoints.** groovybase exposes nothing over HTTP; there is no way to upload, list or
  trigger scripts remotely. The health indicator shows the state, script file names and the error
  message of a failed run, and only as far as your Actuator configuration exposes health details.
- **Table names** from the configuration are accepted only if they are plain SQL identifiers.
- Error messages of failed scripts are stored in the changelog table and written to the log. Do not
  put secrets into exception messages.

## Testing your application

groovybase is active in `@SpringBootTest` as well: the scripts run against the test database when the
test context starts, which is a convenient way to test them. Two things to know:

- With the default `fail-action=exit` a failing script ends the JVM, and that is the JVM running your
  tests. Set `groovybase.fail-action=exception` for tests: the test context then fails to load with a
  `GroovyBaseFailedException` that names the script and carries its error.

  ```java
  @SpringBootTest(properties = "groovybase.fail-action=exception")
  class MyApplicationTests {
  }
  ```

- To keep groovybase out of a test altogether, set `groovybase.enabled=false`.

## Extending

Every bean of the auto-configuration is replaced by declaring a bean of the same type:

| Type | Purpose |
|---|---|
| `DependencyCheck` | Additional dependency checks (any number of beans). |
| `ScriptExecutor` | Support for another script language, selected by file extension. Only Groovy is provided. |
| `ScriptLocator` | Where scripts come from. |
| `ScriptBindingsFactory` | The variables available to scripts. |
| `ChangelogRepository`, `MigrationLock` | Storage of the changelog and the lock. |
| `ExitHandler` | How the application is ended (`run-once`, `fail-action=exit`). |

The module `groovybase-core` has no Spring Boot dependency; `GroovyBaseRunner` can be assembled and
called by hand.

## Limitations

- No rollback of scripts and no undo scripts.
- Groovy only (the script language is behind an interface, other languages are not implemented).
- The changelog and the lock are stored through JDBC only.
- One data source: the application's single (or `@Primary`) `DataSource`.
- Verified on **PostgreSQL** and **H2**. Only portable SQL and column types are used, but other
  databases have not been tested.
- Verified with the Groovy version managed by Spring Boot 4.1 (Groovy 5) and with Groovy 4.

## Building

```
export JAVA_HOME=/path/to/jdk-21
mvn clean install
```

The build runs unit tests and integration tests. Tests against PostgreSQL use Testcontainers and are
skipped when Docker is not available; the same tests always run against H2.

`mvn -Pgroovy4 clean install` runs everything against Groovy 4.

| Module | Content |
|---|---|
| `groovybase-core` | Script model, checksum, planner, changelog, lock, dependency checks, runner. Spring Framework only. |
| `groovybase-spring-boot-starter` | Configuration properties, auto-configuration, readiness, health indicator, `run-once` mode. |

## License

groovybase is licensed under the [Apache License, Version 2.0](LICENSE). It is free to use, modify and
distribute, in non-commercial and commercial projects alike, under the conditions of the license.
