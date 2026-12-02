# groovybase

Groovy scripts that run once, in a fixed order, **after** a Spring Boot application has fully started,
with access to the whole `ApplicationContext`. Think of it as "Liquibase for a running application": the same ideas
(ordered scripts, a changelog table, checksums, a cluster lock), applied to work that cannot be done
during a database migration.

- [Concept](#concept)
- [How it works](#how-it-works)
- [Getting started](#getting-started)
  - [Spring Boot 3 and Spring Boot 4](#spring-boot-3-and-spring-boot-4)
- [Tutorial: adding groovybase to an application](#tutorial-adding-groovybase-to-an-application)
- [Liquibase and Flyway](#liquibase-and-flyway)
- [Scripts](#scripts)
  - [Master file](#master-file)
- [What gets executed](#what-gets-executed)
- [Writing idempotent scripts](#writing-idempotent-scripts)
- [Transactions](#transactions)
  - [Running a script without a transaction](#running-a-script-without-a-transaction)
- [Running in a cluster](#running-in-a-cluster)
- [Where the changelog is kept](#where-the-changelog-is-kept)
- [Waiting for dependencies](#waiting-for-dependencies)
- [Readiness and health](#readiness-and-health)
- [Modes: auto, run-once, off](#modes-auto-run-once-off)
- [Configuration reference](#configuration-reference)
  - [Where the properties go](#where-the-properties-go)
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
| Order | changelog order | the order of the [master file](#master-file) |
| Identity of a change | id, author and file | the path of the script |
| Record of executed changes | `DATABASECHANGELOG` | `GB_CHANGELOG` |
| Checksum of executed changes | validated | validated (`fail` or `warn`) |
| Cluster lock | `DATABASECHANGELOGLOCK`, no expiry | `GB_LOCK`, heartbeat and expiry |
| Failed change | startup fails | recorded as `FAILED`, retried on the next start |
| Rollback | supported | not supported |

Use Liquibase for the schema and groovybase for what comes after it. They do not replace each other,
and they do not have to know about each other either: see [Liquibase and Flyway](#liquibase-and-flyway).

## How it works

groovybase is a library inside your application. There is no server, no agent and no command line tool:
adding the starter registers a listener, and everything happens in the application's own JVM while it
starts.

```
 start of the JVM                                                                     traffic
 ──────────────────────────────────────────────────────────────────────────────────────────►
 │ the application context is built │ ApplicationReadyEvent                    │
 │  · Liquibase / Flyway (if any)   │  3. wait for dependencies                │
 │  · all beans, the web server     │  4. take the lock          GB_LOCK       │
 │  1. scripts are found and        │  5. compare the scripts    GB_CHANGELOG  │
 │     validated                    │     with the changelog                   │
 │  2. readiness is held back       │  6. run what is new, one script          │
 │                                  │     after the other                      │
 │                                  │  7. release the lock                     │
 │◄──────────────── readiness: REFUSING_TRAFFIC ──────────────────────────────►│ ACCEPTING_TRAFFIC
```

**While the application context is being built**

1. The [master file](#master-file) (`classpath:/groovybase/master.xml`) is read, the scripts it lists
   are loaded and their checksums computed. A broken master file, a script that is listed but does
   not exist, or an invalid script header stop the startup here, before anything has been executed.
2. Readiness is held back: the application reports `REFUSING_TRAFFIC` until the scripts have finished.

Your schema migration (Liquibase, Flyway, `spring.sql.init`, Hibernate) runs in this phase as it always
did. groovybase does not touch the database yet. It does not ask the application for its `DataSource`
or its transaction manager either: those are looked up when the scripts are about to run, so
groovybase is never the reason why one of them is created early.

**After the application has started** (`ApplicationReadyEvent`: every bean exists, the web server is
up, `Started MyApplication in 2.1 seconds` is in the log)

3. groovybase waits for the [dependencies](#waiting-for-dependencies) you configured, if any.
4. It takes the [lock](#running-in-a-cluster). If another instance holds it, this one waits, and when
   its turn comes it finds that the work has been done.
5. It reads the changelog and compares it with the scripts. A script that is not in the changelog, or
   whose last execution failed, is going to run; a script with `runOnChange` also runs when its
   content has changed; everything else is up to date. The rules are in [What gets executed](#what-gets-executed).
6. The scripts run in order, each in [its own transaction](#transactions), and each execution is
   recorded in the changelog. The first failure stops the run.
7. The lock is released.

Then readiness switches to `ACCEPTING_TRAFFIC`. If the run failed, `groovybase.fail-action` decides
what happens to the application; by default it exits with a non-zero code, so that an orchestrator
restarts it and the failed script is tried again.

On every later start the same steps run, and step 6 has nothing to do until you add a script.

The whole state of groovybase is two small tables in the application's database: `GB_CHANGELOG` with
one row per script and `GB_LOCK` with a single row. groovybase creates them on its first run. An
application without a relational database keeps the same information in MongoDB or in a local file,
see [Where the changelog is kept](#where-the-changelog-is-kept).

## Getting started

Requirements: Java 17 and Spring Boot 3. This is the groovybase line for Spring Boot 3, version 3.x,
built from the branch `spring-boot-3`; see [Spring Boot 3 and Spring Boot 4](#spring-boot-3-and-spring-boot-4).
The changelog is normally kept in the application's database (any JDBC `DataSource`); applications
without one can use MongoDB or a local file, see [Where the changelog is kept](#where-the-changelog-is-kept).

groovybase is not on Maven Central yet. Until the first release, build it from the sources and install
it into your local Maven repository, see [Building](#building).

```xml
<dependency>
    <groupId>io.github.janzanda</groupId>
    <artifactId>groovybase-spring-boot-starter</artifactId>
    <version>3.0.0-SNAPSHOT</version>
</dependency>
```

Put a script on the classpath, `src/main/resources/groovybase/init-roles.groovy`:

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

and list it in the master file next to it, `src/main/resources/groovybase/master.xml`:

```xml
<groovybase>
    <include file="init-roles.groovy"/>
</groovybase>
```

That is all. On the next start the application becomes ready only after the script has run; on every
later start it is skipped. The two tables groovybase needs are created automatically. The next script
is another file and another line in the master file; scripts run in the order of that list.

A complete, tested sample (a bean lookup plus writes through `jdbc`) is in
[`groovybase-spring-boot-starter/src/test/resources/groovybase`](groovybase-spring-boot-starter/src/test/resources/groovybase).
The [tutorial](#tutorial-adding-groovybase-to-an-application) below goes through the first scripts of
an application step by step.

### Spring Boot 3 and Spring Boot 4

groovybase is built in two lines with the same artifacts and the same features. The major version of
groovybase is the generation of Spring Boot it is built for:

| groovybase | Spring Boot | Java | Built from | Compiled and tested against |
|---|---|---|---|---|
| 3.x | 3 | 17 or later | branch `spring-boot-3` | Spring Boot 3.5.16 |
| 4.x | 4 | 21 or later | branch `main` | Spring Boot 4.1.3 |

Use the version that matches your Spring Boot: each line is compiled against its own generation, and
the other combinations are not tested. The two lines differ where Spring Boot does, and in one point
that concerns the local store:

- **H2 for the local store.** Spring Boot 3 configures an in-memory database for an application that
  has H2 and Spring JDBC on its class path and no `spring.datasource.url`, and groovybase brings
  Spring JDBC. An application that adds H2 only for the
  [local store](#a-local-file-for-applications-without-a-database) therefore gets an in-memory
  `DataSource`, groovybase keeps its changelog there, and every script runs again on every start. Use
  SQLite for the local store on Spring Boot 3, or see
  [A local file](#a-local-file-for-applications-without-a-database) for how to keep H2.

A change is made on `main` and ported to `spring-boot-3`, so both lines have the same features and
fixes. [CHANGELOG.md](CHANGELOG.md) lists the changes release by release and says so where a change is
in one line only. A check on this branch
([`.github/scripts/check-ports.sh`](.github/scripts/check-ports.sh), run by its CI workflow and once a
week by the one of `main`) fails while a commit of `main` has no counterpart here; a commit this line
does not need is listed in [`.github/not-ported.txt`](.github/not-ported.txt).

## Tutorial: adding groovybase to an application

This walk-through adds groovybase to an existing Spring Boot application. The example application uses
PostgreSQL, Liquibase and Actuator and has a table `app_role` with a service on top of it; with another
database or another migration tool the steps are the same. The log lines and query results below were
produced by running exactly these steps with the Spring Boot 4 line (Spring Boot 4.1.3, PostgreSQL 17);
they were not recorded again for Spring Boot 3. Timestamps are left out.

### 1. Add the dependency

```xml
<dependency>
    <groupId>io.github.janzanda</groupId>
    <artifactId>groovybase-spring-boot-starter</artifactId>
    <version>3.0.0-SNAPSHOT</version>
</dependency>
```

Nothing has to be configured. With the default settings groovybase

- uses the application's `DataSource` and creates its two tables there on the first run, so the
  database user needs the right to create tables once (or you create them yourself, see
  [Liquibase and Flyway](#liquibase-and-flyway));
- needs two connections from the connection pool while scripts run;
- reads the master file `src/main/resources/groovybase/master.xml` and runs the scripts it lists.

### 2. Decide what the first script should do

A script is the place for work that needs the running application. In the example the application has
this service, and the roles it manages have to exist before anybody can log in:

```java
@Service
public class RoleService {

    private final JdbcClient jdbc;

    public RoleService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(String name) {
        return this.jdbc.sql("SELECT COUNT(*) FROM app_role WHERE name = ?").param(name)
                .query(Integer.class).single() > 0;
    }

    @Transactional
    public void create(String name) {
        this.jdbc.sql("INSERT INTO app_role (name) VALUES (?)").param(name).update();
    }
}
```

The table `app_role` is created by the application's Liquibase changelog, as before.

### 3. Write the script and list it

`src/main/resources/groovybase/init-roles.groovy`:

```groovy
import com.example.demo.RoleService

def roles = ctx.getBean(RoleService)

['ADMIN', 'EDITOR', 'READER'].each { name ->
    if (!roles.exists(name)) {
        roles.create(name)
        log.info('Created role {}', name)
    }
}
```

`ctx` is the application context and `log` a logger; all variables are listed under
[Scripts](#variables-available-in-a-script). The script checks before it creates, because a script can
run more than once (see [Writing idempotent scripts](#writing-idempotent-scripts)).

The name of the file is up to you. What makes it a script of the application is its line in the
[master file](#master-file), `src/main/resources/groovybase/master.xml`:

```xml
<groovybase>
    <include file="init-roles.groovy"/>
</groovybase>
```

### 4. Start the application

Liquibase runs first, the application starts, and then the script runs:

```
INFO  com.example.demo.DemoApplication      : Started DemoApplication in 1.748 seconds (process running for 1.903)
INFO  cz.groovybase.jdbc.JdbcTables         : Created table GB_LOCK
INFO  cz.groovybase.jdbc.JdbcTables         : Created table GB_CHANGELOG
INFO  cz.groovybase.runner.GroovyBaseRunner : 1 script(s) found, 0 up to date, 1 to execute
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing init-roles.groovy (new)
INFO  groovybase.script.init-roles          : Created role ADMIN
INFO  groovybase.script.init-roles          : Created role EDITOR
INFO  groovybase.script.init-roles          : Created role READER
INFO  cz.groovybase.runner.GroovyBaseRunner : Executed init-roles.groovy in 290 ms
INFO  cz.groovybase.runner.GroovyBaseRunner : groovybase finished successfully in 316 ms, 1 script(s) executed
```

The database now contains the roles and the record of the script:

```
demo=> SELECT script_id, script_type, file_name, status, exec_count, duration_ms FROM gb_changelog;
      script_id      | script_type |     file_name     | status  | exec_count | duration_ms
---------------------+-------------+-------------------+---------+------------+-------------
 P:init-roles.groovy | VERSIONED   | init-roles.groovy | SUCCESS |          1 |         287
```

The script is known by its path, the one the master file gives it: that is the `P:` in `script_id`.
`VERSIONED` is how the changelog calls a script that is executed once.

The application is ready (with `management.endpoint.health.probes.enabled=true` and
`management.endpoint.health.show-details=always`):

```
GET /actuator/health/readiness   ->  200  {"status":"UP"}
GET /actuator/health/groovybase  ->  200  {"status":"UP","details":{"state":"ok","phase":"SUCCEEDED",
                                           "executedScripts":1,"plannedScripts":1, ...}}
```

### 5. Start it again

Nothing is executed, because the script is in the changelog with the same checksum:

```
INFO  cz.groovybase.runner.GroovyBaseRunner : 1 script(s) found, 1 up to date, 0 to execute
INFO  cz.groovybase.runner.GroovyBaseRunner : groovybase finished successfully in 25 ms, 0 script(s) executed
```

This is all groovybase costs on a normal start: a handful of small statements that check its tables,
take and release the lock and read the changelog.

### 6. Ship the next change

A change is always a new file and a new line in the master file. Here are two: a script for work that
has to happen once, and one that has to follow its own content.

`add-auditor.groovy`

```groovy
import com.example.demo.RoleService

def roles = ctx.getBean(RoleService)
if (!roles.exists('AUDITOR')) {
    roles.create('AUDITOR')
}
```

`role-descriptions.groovy`

```groovy
def descriptions = [ADMIN: 'Full access', EDITOR: 'Can change content', READER: 'Read only', AUDITOR: 'Reads the audit log']

descriptions.each { name, text ->
    jdbc.update('UPDATE app_role SET description = ? WHERE name = ?', text, name)
}
```

`master.xml`, where `runOnChange="true"` makes the second one run again whenever its content changes:

```xml
<groovybase>
    <include file="init-roles.groovy"/>
    <include file="add-auditor.groovy"/>
    <include file="role-descriptions.groovy" runOnChange="true"/>
</groovybase>
```

On the next start only the new scripts run, in the order of the master file:

```
INFO  cz.groovybase.runner.GroovyBaseRunner : 3 script(s) found, 1 up to date, 2 to execute
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing add-auditor.groovy (new)
INFO  cz.groovybase.runner.GroovyBaseRunner : Executed add-auditor.groovy in 261 ms
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing role-descriptions.groovy (new)
INFO  cz.groovybase.runner.GroovyBaseRunner : Executed role-descriptions.groovy in 32 ms
```

```
         script_id          | script_type |        file_name         | status  | exec_count
----------------------------+-------------+--------------------------+---------+------------
 P:init-roles.groovy        | VERSIONED   | init-roles.groovy        | SUCCESS |          1
 P:add-auditor.groovy       | VERSIONED   | add-auditor.groovy       | SUCCESS |          1
 P:role-descriptions.groovy | REPEATABLE  | role-descriptions.groovy | SUCCESS |          1
```

### 7. Do not edit a script that has been executed

Suppose somebody adds a role to `init-roles.groovy` instead of writing a new script. The application
refuses to start, because what the changelog says was executed is no longer what the file contains:

```
ERROR cz.groovybase.runner.GroovyBaseRunner : groovybase failed after 31 ms (VALIDATION): Already executed script was
      modified: init-roles.groovy (executed 2026-11-30T11:43:37.343850Z as init-roles.groovy with checksum
      4e11...b980, now e3a4...6a85). A script that has been executed must not change, unless the master file gives
      it runOnChange="true"; put the change into a new script. If the script had to be repaired and is not to be
      executed again where it has been executed, give it validChecksum="<the checksum it was executed with>" in
      the master file. groovybase.checksum-mismatch=warn tolerates every modified script.
ERROR c.g.autoconfigure.GroovyBaseTrigger   : groovybase failed, shutting the application down with exit code 2
      (groovybase.fail-action=exit)
```

Restore the file and put the change into a new script. Scripts with `runOnChange="true"` are the
exception: they are meant to be edited. Do not rename or move an executed script either: its path is
its identity, so under a new path it is a new script and runs again.

A script that is wrong itself, and has to be put right in its own file, is another matter: see
[Repairing a script that has been executed](#repairing-a-script-that-has-been-executed).

### 8. See what a failure looks like

`assign-default-role.groovy`, added to the end of the master file, creates a role and then fails:

```groovy
import com.example.demo.RoleService

def roles = ctx.getBean(RoleService)
roles.create('GUEST')
if (!roles.exists('DEFAULT')) {
    throw new IllegalStateException('role DEFAULT is missing')
}
```

```
INFO  cz.groovybase.runner.GroovyBaseRunner : 4 script(s) found, 3 up to date, 1 to execute
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing assign-default-role.groovy (new)
ERROR cz.groovybase.runner.GroovyBaseRunner : Script assign-default-role.groovy failed after 265 ms
ERROR cz.groovybase.runner.GroovyBaseRunner : groovybase failed after 293 ms (SCRIPT): Script assign-default-role.groovy
      failed: java.lang.IllegalStateException: role DEFAULT is missing
ERROR c.g.autoconfigure.GroovyBaseTrigger   : groovybase failed, shutting the application down with exit code 1
      (groovybase.fail-action=exit)
```

Three things have happened:

- The script ran in a transaction, so the role `GUEST` it had created is gone again.
- The failure is in the changelog:

  ```
            script_id           | status | exec_count |                      error_message
  ------------------------------+--------+------------+----------------------------------------------------------
   P:assign-default-role.groovy | FAILED |          1 | java.lang.IllegalStateException: role DEFAULT is missing
  ```

- The process ended with exit code 1 and never became ready, so no traffic reached it. The other ways
  to react are described under [Readiness and health](#readiness-and-health).

A failed script may be changed. Fix it, start the application, and it is tried again (here
`role-descriptions.groovy` was edited in the same release, so it runs again too, at its place in the
master file):

```
INFO  cz.groovybase.runner.GroovyBaseRunner : 4 script(s) found, 2 up to date, 2 to execute
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing role-descriptions.groovy (changed)
INFO  cz.groovybase.runner.GroovyBaseRunner : Executed role-descriptions.groovy in 258 ms
INFO  cz.groovybase.runner.GroovyBaseRunner : Executing assign-default-role.groovy (retry after a failed execution)
INFO  cz.groovybase.runner.GroovyBaseRunner : Executed assign-default-role.groovy in 56 ms
INFO  cz.groovybase.runner.GroovyBaseRunner : groovybase finished successfully in 342 ms, 2 script(s) executed
```

The changelog now shows `SUCCESS` and `exec_count` 2 for both of them.

### 9. Run the scripts in your tests

The scripts also run when a `@SpringBootTest` starts the application, against the test database. Tell
groovybase to fail the test context instead of ending the JVM:

```java
@SpringBootTest(properties = "groovybase.fail-action=exception")
class DemoApplicationTests {

    @Autowired
    private RoleService roles;

    @Test
    void scriptsHaveRunWhenTheContextIsReady() {
        assertThat(this.roles.exists("ADMIN")).isTrue();
    }
}
```

More in [Testing your application](#testing-your-application).

### 10. Deploy

Nothing changes in how the application is deployed, with one thing to check: traffic must be routed by
readiness. In Kubernetes that is a readiness probe on `/actuator/health/readiness`:

```yaml
readinessProbe:
  httpGet:
    path: /actuator/health/readiness
    port: 8080
```

With several replicas each of them runs the steps above when it starts. The lock lets one of them
execute the scripts while the others wait, and none of them receives traffic before the scripts have
finished. If you prefer a separate job that runs the scripts before the application is rolled out, the
same image does that with `--groovybase.mode=run-once`, see
[Modes](#modes-auto-run-once-off).

## Liquibase and Flyway

groovybase does not integrate with Liquibase or Flyway, and it does not need to. There is nothing to
include in a Liquibase changelog, no extension to install and no bean to wire:

- **No dependency.** The starter depends on neither of them and behaves the same with Liquibase, with
  Flyway, with `schema.sql`, with Hibernate creating the schema, or with no schema tool at all.
- **The order takes care of itself.** Spring Boot runs Liquibase and Flyway while the application
  context is being built. groovybase starts after `ApplicationReadyEvent`. A script therefore always
  sees the schema of the version that is starting; if the schema migration fails, the application does
  not start and no script runs.
- **Separate bookkeeping.** Liquibase keeps `DATABASECHANGELOG` and its lock, groovybase keeps
  `GB_CHANGELOG` and `GB_LOCK`. Neither reads the tables of the other.
- In mode `run-once` the application context starts as usual, so Liquibase or Flyway run there too
  before the scripts.

### Creating the tables with your migration tool

The one place where the two can meet is optional. By default groovybase creates its two tables itself
on the first run. If the database user of the application must not run DDL, or you want every table of
the schema to come from one place, create them in your schema migration. groovybase only creates a
table that is missing.

The DDL for every supported database is in the jar, as
`cz/groovybase/jdbc/schema-<database>.sql`
([sources](groovybase-core/src/main/resources/cz/groovybase/jdbc)). A Liquibase changeset can execute
the script straight from the class path:

```yaml
databaseChangeLog:
  - changeSet:
      id: groovybase-tables
      author: me
      preConditions:
        - onFail: MARK_RAN
        - not:
            - tableExists:
                tableName: gb_changelog
      changes:
        - sqlFile:
            path: cz/groovybase/jdbc/schema-postgresql.sql
```

The precondition is for databases in which groovybase has already created the tables: there the
changeset is marked as executed instead of failing with "relation already exists". (Verified with
Liquibase 5.0 and PostgreSQL in both situations.)

With Flyway, copy the content of the script into a migration of your own.

The scripts use the default table names. If you changed `groovybase.table` or `groovybase.lock-table`,
`JdbcSchema.script(platform, changelogTable, lockTable)` returns the script for your names.

## Scripts

A script is a Groovy file. Which files are scripts of the application, and in which order they run,
is written in one place: the master file.

### Master file

The master file is the counterpart of a Liquibase master changelog: an XML file that lists the scripts
in the order in which they run. groovybase looks for it at `classpath:/groovybase/master.xml`, which in
a Maven or Gradle project is the file `src/main/resources/groovybase/master.xml`. Another place is
set with `groovybase.master-file`; the location needs a prefix, `classpath:/…` or `file:/…`.

A small application has one master file with its scripts next to it:

```xml
<groovybase>
    <include file="init-roles.groovy"/>
    <include file="create-admin.groovy"/>
</groovybase>
```

A larger one can give every release a directory and a master file of its own:

```
src/main/resources/groovybase/
├── master.xml
├── 1.0/
│   ├── create-admin.groovy
│   └── init-roles.groovy
├── 1.1/
│   ├── init-roles.groovy
│   └── master.xml
└── common/
    ├── rebuild-search-index.groovy
    └── refresh-permissions.groovy
```

`groovybase/master.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<groovybase>
    <include file="1.0/init-roles.groovy"/>
    <include file="1.0/create-admin.groovy"/>
    <include file="common/refresh-permissions.groovy" runOnChange="true"/>
    <include file="1.1/master.xml"/>
</groovybase>
```

`groovybase/1.1/master.xml`:

```xml
<groovybase>
    <include file="init-roles.groovy"/>
    <include file="../common/rebuild-search-index.groovy" runOnChange="true"/>
</groovybase>
```

The scripts run in the order in which they are listed, an included master file at the place of its
include: `1.0/init-roles.groovy`, `1.0/create-admin.groovy`, `common/refresh-permissions.groovy`,
`1.1/init-roles.groovy`, `common/rebuild-search-index.groovy`.

**The list**

- **Paths.** A `file` without a prefix is relative to the master file it stands in, `../` included,
  and must not start with `/`. A `file` with a prefix (`classpath:/shared/cleanup.groovy`,
  `file:/etc/app/scripts/fix.groovy`) is taken as it is. Every script is listed by name; there is no
  wildcard and no include of a whole directory.
- **Nesting.** A file whose name ends with `.xml` is another master file.
- **Order.** The scripts run in the order of the list and in no other: a script with `runOnChange`
  runs at its place, not after the others.
- **Only what is listed runs.** A file that lies next to a master file but is in no list is not a
  script. It is neither executed nor checked.
- **No master file, no scripts.** An application that has no master file at the default location
  starts as usual and runs nothing. A master file you configured with `groovybase.master-file` must
  exist.

**Names and identity**

- A script can have any file name with an extension; the extension selects the script language
  (`.groovy`). The name itself means nothing to groovybase: `V001__init.groovy` is a name like any
  other.
- A script is **identified by its path**: the path the master files spell out, relative to the
  directory of the outermost master file (`1.0/init-roles.groovy` above; for a file with a prefix,
  the location with its prefix). The path does not depend on where the application or its jar is
  installed. It can be 190 characters long.
- Two files with the same name in different directories are two scripts. In the log, in the changelog
  and in the variable `scriptName` a script goes by its path.
- **Moving or renaming** a script gives it a new identity, so it is executed again, as in Liquibase.
  The record of the old path stays in the changelog and is mentioned in the log at every start
  (`… changelog entry has no script any more`) until you have it removed, see
  [Changelog entries without a script](#changelog-entries-without-a-script).

**Once, or on every change**

- A script is executed once and must not change afterwards.
- With `runOnChange="true"` it is executed again whenever its content changes.
- With `validChecksum="…"` a script that is executed once, and had to be repaired after it was
  executed, names the checksums of its earlier contents. Where one of those was executed, the script
  is left alone, see
  [Repairing a script that has been executed](#repairing-a-script-that-has-been-executed).

**Strict.** The application does not start if a master file you configured does not exist, or if a
master file is not well-formed XML, has a document type, an unknown element or an unknown attribute,
lists a file that does not exist or the same file twice, lists a script without a file extension or
with one no script language is registered for, gives a script a `validChecksum` that is not a checksum,
or if master files include each other.

**Scripts outside the application artifact**

The master file does not have to be inside the jar. With

```properties
groovybase.master-file=file:/etc/myapp/groovybase/master.xml
```

it is read from the file system, and the scripts it lists without a prefix are read from its
directory:

```
/etc/myapp/groovybase/
├── master.xml
├── fix-tenant-42.groovy
└── load-demo-data.groovy
```

This is how scripts that belong to one environment are run, and how a script is tried without building
the application again. There is no setting for a directory of scripts: the master file is the only
source of scripts, and where it lies decides where they are read from.

- The identity of such a script is still its path relative to the master file
  (`fix-tenant-42.groovy`), so it does not change when the directory is mounted somewhere else.
- Whoever can write to that directory runs code in your application. Read [Security](#security) first.

### Variables available in a script

| Variable | Type | Meaning |
|---|---|---|
| `ctx` | `ApplicationContext` | The application context: `ctx.getBean(MyService)` |
| `log` | `org.slf4j.Logger` | Logger named `groovybase.script.` plus the path of the script without its extension. The directories of the path are levels of the logger name, and a dot inside a name becomes `_`: `1.0/init-roles.groovy` logs as `groovybase.script.1_0.init-roles`, so a log level for `groovybase.script.1_0` applies to all scripts of that directory |
| `env` | `Environment` | `env.getProperty('app.tenant')` |
| `jdbc` | `JdbcTemplate` | The application's `JdbcTemplate`. Not defined if the application has no `DataSource` |
| `tx` | `TransactionTemplate` | For scripts that manage transactions themselves. Not defined if the application has no transaction manager |
| `lock` | `ScriptLock` | The lock of the run: `lock.ensureHeld()` throws once it is lost. Meant for scripts that commit their work in steps, see [Stopping when the lock is lost](#stopping-when-the-lock-is-lost) |
| `target` | `MigrationTarget` | The database the script is being run on, in an application with [several databases](#several-databases): `target.name()`. Not defined otherwise |
| `scriptName` | `String` | Path of the script, as the master files spell it out |

Scripts are compiled against the application class loader, so they can `import` any class of the
application. Each script runs in a Groovy engine of its own; scripts do not share variables.

Script files are read as UTF-8.

## What gets executed

groovybase keeps one row per script in the changelog table (`GB_CHANGELOG`; in MongoDB one document
per script with the same information):

| Column | Meaning |
|---|---|
| `SCRIPT_ID` | Identity of the script: `P:` followed by its path (primary key) |
| `SCRIPT_TYPE` | `VERSIONED` for a script that is executed once, `REPEATABLE` for one with `runOnChange="true"` |
| `DESCRIPTION` | Name of the file without its directories and its extension |
| `FILE_NAME` | Path of the script |
| `CHECKSUM` | SHA-256 of the normalized content that was executed |
| `STATUS` | `SUCCESS` or `FAILED` |
| `EXECUTED_AT`, `DURATION_MS` | Start and duration of the last execution |
| `ERROR_MESSAGE` | Error of a failed execution: at most 2000 characters, on Oracle also at most 4000 bytes. If the store does not accept the record with that message, it is written with the message cut to 500 characters instead |
| `EXECUTED_BY` | Host name and instance id |
| `EXEC_COUNT` | Number of executions so far, including failed ones |

On every run the scripts are compared with the changelog:

| Script | Changelog | Result |
|---|---|---|
| any | no entry | executed |
| any | `FAILED` | executed again, whether or not it was changed |
| any | `SUCCESS`, same checksum | skipped |
| executed once | `SUCCESS`, a different checksum that its `validChecksum` lists | skipped, see [Repairing a script that has been executed](#repairing-a-script-that-has-been-executed) |
| executed once | `SUCCESS`, any other checksum | error (`groovybase.checksum-mismatch=fail`, default) or a warning (`warn`); never executed again |
| `runOnChange="true"` | `SUCCESS`, different checksum | executed again |

Order: the one the [master file](#master-file) lists.

Further rules:

- **Fail-fast.** When a script fails, the remaining scripts are not started.
- **Checksum.** The checksum ignores a byte order mark, the kind of line endings (CRLF/LF) and
  trailing blank lines. Every other change counts.
- **Out of order.** A new script that is listed before an already executed one is executed, with a
  warning in the log. This matches Liquibase, not Flyway.
- **Removed scripts.** A changelog entry whose script is no longer listed is reported at `INFO` level
  at every start and otherwise ignored, see
  [Changelog entries without a script](#changelog-entries-without-a-script).
- **`checksum-mismatch=warn`** keeps the changelog as it is: it still records the checksum that was
  really executed, so the warning is repeated on every start.

### Repairing a script that has been executed

A script that has been executed must not change. Now and then one has to, all the same: it turns out
to be wrong for data it had not met before, and what has to be put right is the script itself. With
[several databases](#several-databases) this is the usual way of things, because a script that fails
on one database has been executed on the ones before it.

Repair the script, and say in the master file which earlier content of it is as good as the repaired
one, by the checksum that content was executed with:

```xml
<include file="1.0/init-roles.groovy"
         validChecksum="24faf7050b0c679ae8775518e1622205156baed741c50f6b3849ba6efed30e56"/>
```

| Changelog of the database | What happens to the repaired script there |
|---|---|
| `SUCCESS` with a checksum that `validChecksum` lists | Nothing. It is not executed again, and its changed content is not an error. The changelog keeps the checksum that was really executed. |
| `FAILED` | It is executed, as every script whose last execution failed. |
| no entry | It is executed, as every new script. |
| `SUCCESS` with another checksum | Error or warning, as for every modified script. |

- The checksum is the value of `CHECKSUM` in the changelog. The message about the modified script
  shows it too: `executed … with checksum …`. `validChecksum` takes it in full, all 64 hexadecimal
  digits; the log output quoted on this page shortens checksums, the real message does not.
- Several checksums are separated by commas or white space. A script that was repaired twice lists
  both earlier checksums if both were executed somewhere.
- The attribute stays for as long as some database may have the earlier content in its changelog.
- It does not go with `runOnChange="true"`: such a script is executed again when it changes.

The repaired script is **not executed** where the earlier content succeeded. What the earlier content
did there stays as it is; if that has to be put right as well, it takes another script.
`groovybase.checksum-mismatch=warn` is the blunt alternative: it tolerates every modified script, and
repeats its warning at every start.

### Changelog entries without a script

A changelog entry has no script any more when its script was taken off the master file, or when the
script was moved or renamed and is a new script under its new path. groovybase keeps such an entry and
says so at every start:

```
1 changelog entry has no script any more: [P:1.0/init-roles.groovy]. It stays in the changelog and is reported at every start; groovybase.orphaned-entries=delete removes it.
```

To have such entries removed, start the application with `groovybase.orphaned-entries=delete`, for
one start or for good:

```
java -jar app.jar --groovybase.orphaned-entries=delete
```

The entries are deleted while the lock is held, before the scripts run, and the log names them:

```
Deleted 1 changelog entry that had no script any more: [P:1.0/init-roles.groovy]
```

No SQL is needed, and it works the same in every [store](#where-the-changelog-is-kept). Before you
use it:

- **A deleted entry is forgotten.** If its script is listed again later, nothing says that it has been
  executed, and it runs again.
- **All instances must list the same scripts.** While an older version of the application is still
  running, or can still be started (a rolling update, a rollback), the scripts that only the older
  version lists have no script in the new one. Once their entries are deleted, the older version
  runs them again. Clean up when the older version is gone.
- **The master file must be the right one.** Entries are compared with the scripts of the configured
  master file, so with a wrong `groovybase.master-file` every entry looks abandoned. An application
  that finds no scripts at all deletes nothing.
- Nothing is deleted when the run ends before it gets to the scripts, for example because a script
  that has been executed was modified.
- A `ChangelogRepository` of your own takes part by implementing `delete`. One that does not keeps
  its entries, and the log says so.

## Writing idempotent scripts

**A script must be safe to run more than once.** A script whose execution failed is run again on the
next start, and it may already have done part of its work:

- A script that runs in a transaction is rolled back when it fails, but only its database work on the
  application's data source. Calls to other systems, messages sent, files written are not undone.
- A script that runs without a transaction keeps everything it did before the failure.
- A script without a transaction may even be recorded as failed although it completed, if writing
  the record itself failed (for example the database went away at that moment).
- In a cluster, a script can in the worst case be started by a second instance while the first one
  is still running it, if the first one could not renew the lock for longer than
  `groovybase.lock-ttl`. The first instance then rolls its transaction back instead of committing,
  but what the script did outside the transaction stays, and the second instance does it again (see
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

Scripts with `runOnChange="true"` are executed again after every change, so they must be idempotent
by nature.

## Transactions

By default every script runs in **its own transaction** of the application's
`PlatformTransactionManager`. The changelog record of a successful script is written in that same
transaction, so the work of the script and its record commit together or not at all. Work done
through JPA repositories, `@Transactional` services and `jdbc` all takes part in it.

That holds when the changelog is in the application's database (store `jdbc`, the default). With the
`mongodb` and `local` stores the record cannot be part of the transaction and is written right after
it has committed, see [Where the changelog is kept](#where-the-changelog-is-kept).

Notes:

- The transaction manager must manage the data source that holds the changelog table. With a single
  data source (plain JDBC or JPA) this is always the case.
- If the application has no single `PlatformTransactionManager` bean, scripts use plain JDBC
  transactions on the data source.
- An application that has neither a `DataSource` nor a transaction manager runs its scripts without a
  transaction.
- groovybase needs two connections from the pool at the same time: one for the running script and
  one for the lock heartbeat.

### Running a script without a transaction

A script that calls external services, or that wants to commit in batches, should run without a
transaction. There are two switches, and they are set in two different places:

| | For all scripts | For one script |
|---|---|---|
| **What** | the property `groovybase.transactional` | the directive `// groovybase: transactional=…` |
| **Where** | in the configuration of the application, see [Where the properties go](#where-the-properties-go) | in the script file itself, at its top |
| **Values** | `true` (the default) or `false` | `true` or `false` |

The directive wins. A script that has one runs the way the directive says, whatever the property is;
a script without a directive follows the property.

**For all scripts**, in `application.properties` (or the same key in `application.yml`):

```properties
groovybase.transactional=false
```

**For one script**, at the top of the script file:

```groovy
// groovybase: transactional=false

customers.each { batch ->
    tx.executeWithoutResult { importer.importBatch(batch) }   // one transaction per batch
}
```

**The `//` is part of the directive: keep it.** The line is written as a Groovy comment on purpose.
Groovy skips it, and groovybase reads it from the text of the file. It is not a setting that
somebody commented out, and removing the `//` does not switch anything on:

| Written as | What happens |
|---|---|
| `// groovybase: transactional=false` | Read. The script runs without a transaction. |
| `//groovybase:transactional=FALSE` | Read as well: spaces and upper or lower case do not matter. |
| `groovybase: transactional=false` | **Not read.** Without the `//` this is valid Groovy (a label and an assignment), so the script runs without any error and follows the property, as if the line were not there. |
| `/* groovybase: transactional=false */` | **Not read.** Only `//` comments are looked at. |
| `// groovybase: transactional=false because of batches` | Error at startup: nothing may follow the value. |
| `// groovybase: transactional=maybe` | Error at startup: the value must be `true` or `false`. |
| `// groovybase: timeout=5` | Error at startup: `transactional` is the only directive there is. |

**The directive goes before the first line of code.** Only blank lines and other `//` comments may
stand above it. A directive further down is not read and nothing reports it. That includes a
directive below an `import`, and one below a `/* … */` comment such as a licence header. In this
script the directive is **not** read, because a block comment stands above it:

```groovy
/*
 * Copyright 2026 Example Ltd.
 */
// groovybase: transactional=false

importer.importAll()
```

Put the directive first and the block comment below it.

**To see what was applied**, look at the line groovybase logs when it starts a script. A script that
runs without a transaction says so:

```
Executing 1.1/import-customers.groovy (new, no transaction)
Executing 1.1/add-roles.groovy (new)
```

Two more things:

- `// groovybase: transactional=true` does the opposite: with `groovybase.transactional=false` that
  one script still runs in a transaction.
- The directive is part of the content of the script. Adding or changing it in a script that has
  already been executed is a change of that script and is treated as one, see
  [What gets executed](#what-gets-executed). The property is not part of any script and can be
  changed between two starts freely.

### Stopping when the lock is lost

A script that runs in a transaction of groovybase has nothing to do about the lock: if the lock is
lost while it runs, its transaction is rolled back, see [Running in a cluster](#running-in-a-cluster).
A script that runs without one and commits its work itself, typically a loop with one transaction per
tenant or per batch, cannot be taken back, and it is not interrupted either. Left alone it carries on
to its end, while another instance that has taken the lock over may be doing the same work.

Such a script asks for the lock itself, through the variable `lock`:

```groovy
// groovybase: transactional=false

tenants.each { tenant ->
    lock.ensureHeld()                 // do not start the next tenant once the lock is lost
    tx.executeWithoutResult {
        migrate(tenant)
        lock.ensureHeld()             // do not commit a tenant during which the lock was lost
    }
}
```

- `lock.ensureHeld()` returns while this run holds the lock and throws a `LockLostException` once the
  lock is lost. Between two steps it stops the script before the next step. As the last statement of
  a transaction of the script it makes that transaction roll back.
- What the script has committed before stays. The script is **not recorded**, neither as executed nor
  as failed; no further script is started and the run fails ([exit code](#exit-codes) 5). The script
  is therefore executed again from its beginning, so its steps must be safe to repeat, see
  [Writing idempotent scripts](#writing-idempotent-scripts).
- **Let the exception out.** `lock.isValid()` answers the same question without throwing, for a script
  that has something to tidy up first. A script that then simply returns has finished as far as
  groovybase can tell, and is recorded as executed.
- A script notices the loss only where it asks. Ask at least once per step.
- If your own `ScriptBindingsFactory` defines a variable called `lock`, that one is what the scripts
  see.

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
- The holder checks that the lock is still its own twice per script: before it starts the script, and
  again when the script has finished, before anything is committed. If the lock was lost meanwhile
  (its renewals failed for the whole `lock-ttl`, so another instance may have taken it over), the
  transaction of the script is rolled back, the script is not recorded, no further script is started
  and the run fails ([exit code](#exit-codes) 5).
- A running script is not interrupted, and only its transaction can be taken back. A script that runs
  [without a transaction](#running-a-script-without-a-transaction) keeps what it did and is recorded
  as executed; the run fails all the same. Such a script can ask for the lock itself and stop between
  its steps, see [Stopping when the lock is lost](#stopping-when-the-lock-is-lost).
- The second check is made just before the commit, it is not part of it. A lock that expires between
  the two is not noticed, which is one more reason to
  [write idempotent scripts](#writing-idempotent-scripts).

Nothing depends on Kubernetes; the same mechanism works for a single Docker container.

The lock lives where the changelog lives. In MongoDB it is a document that is taken, renewed and
expired the same way. The local store is a file on one machine, so its lock only protects the
processes that share that file, see [Where the changelog is kept](#where-the-changelog-is-kept).

**Why not ShedLock?** ShedLock is designed for scheduled tasks: when the lock is taken, the task is
skipped. groovybase needs the opposite, to wait for the lock and then re-check what is left to do, so
the waiting loop would have to be written around ShedLock anyway. ShedLock also does not create its
table and would add a dependency for what is one conditional `UPDATE` plus a heartbeat. The lock is
behind the `MigrationLock` interface, so it can be replaced.

## Where the changelog is kept

The changelog and the lock always live together, in one of three places:

| `groovybase.store` | Changelog and lock | Chosen by `auto` when |
|---|---|---|
| `jdbc` | Two tables in the database of the application | the application has a `DataSource` |
| `mongodb` | Two collections in the MongoDB database of the application | it has no `DataSource`, the module `groovybase-mongodb` is on the class path and there is a `MongoDatabaseFactory` bean |
| `local` | A private H2 or SQLite database in a local directory | it has neither, and the H2 or the SQLite driver is on the class path |

`auto` is the default and takes the first row that applies. If none does, the application does not
start and the message says what is missing. With `auto`, an application that has several `DataSource`
beans and none of them `@Primary` does not start either: groovybase does not guess which database is
meant.

The store is chosen when the scripts are about to run, not while the application context is built. An
application that starts its scripts with a [`trigger-event`](#properties) of its own is therefore
running by then: the error goes to the code that published the event, and the application stays not
ready.

One thing differs between the stores. Only `jdbc` can write the record of a script **in the script's
own transaction**. With `mongodb` and `local` the record is written right after the script (and its
transaction, if it has one) has finished. If the application dies in between, or the store cannot be
reached at that moment, the script is not recorded as successful and runs again on the next start -
one more reason to write [idempotent scripts](#writing-idempotent-scripts).

### Relational databases

The SQL statements groovybase executes are the same everywhere. What depends on the database are the
column types of its two tables and, on some databases, the query for the current time that the lock
uses. groovybase recognises the database from the JDBC metadata.

| Database | Schema script | Status |
|---|---|---|
| PostgreSQL | `schema-postgresql.sql` | Tested: changelog, lock and whole application runs (PostgreSQL 17) |
| H2 | `schema-h2.sql` | Tested: changelog, lock and whole application runs |
| MySQL | `schema-mysql.sql` | Tested: changelog and lock (MySQL 8.4) |
| MariaDB | `schema-mariadb.sql` | Tested: changelog and lock (MariaDB 11.8) |
| HSQLDB | `schema-hsqldb.sql` | Tested: changelog and lock |
| SQLite | `schema-sqlite.sql` | Tested: changelog and lock, and as the local store |
| Oracle Database | `schema-oracle.sql` | Not in the test suite. Checked by hand with whole applications on Oracle 19c: groovybase created the tables with these types, executed and recorded scripts, and recorded and retried a failed one. The script file itself has not been run |
| Microsoft SQL Server | `schema-sqlserver.sql` | Not in the test suite. Checked by hand with whole applications on SQL Server 2022: groovybase created the tables with these types, executed and recorded scripts, and recorded and retried a failed one. The script file itself has not been run. Needs SQL Server 2016 or later |
| IBM Db2 | `schema-db2.sql` | Not tested; written from the documentation |
| any other | `schema-generic.sql` | Standard SQL types (`VARCHAR`, `TIMESTAMP`, `BIGINT`, `INTEGER`) |

"Tested" means the test suite of groovybase runs against that database on every build. The scripts are
in the jar under `cz/groovybase/jdbc/`
([sources](groovybase-core/src/main/resources/cz/groovybase/jdbc)) and are exactly the DDL groovybase
executes when it creates the tables itself, for example for Oracle:

```sql
CREATE TABLE GB_CHANGELOG (
    SCRIPT_ID VARCHAR2(200 CHAR) NOT NULL,
    SCRIPT_TYPE VARCHAR2(10 CHAR) NOT NULL,
    DESCRIPTION VARCHAR2(200 CHAR) NOT NULL,
    FILE_NAME VARCHAR2(255 CHAR) NOT NULL,
    CHECKSUM VARCHAR2(64 CHAR) NOT NULL,
    STATUS VARCHAR2(10 CHAR) NOT NULL,
    EXECUTED_AT TIMESTAMP(6) NOT NULL,
    DURATION_MS NUMBER(38) NOT NULL,
    ERROR_MESSAGE VARCHAR2(2000 CHAR),
    EXECUTED_BY VARCHAR2(255 CHAR) NOT NULL,
    EXEC_COUNT NUMBER(38) NOT NULL,
    CONSTRAINT PK_GB_CHANGELOG PRIMARY KEY (SCRIPT_ID)
);

CREATE TABLE GB_LOCK (
    ID NUMBER(38) NOT NULL,
    LOCKED_BY VARCHAR2(255 CHAR),
    LOCKED_AT NUMBER(38),
    EXPIRES_AT NUMBER(38),
    CONSTRAINT PK_GB_LOCK PRIMARY KEY (ID)
);

INSERT INTO GB_LOCK (ID) VALUES (1);
```

Why the types differ: Oracle has no `BIGINT`; `TIMESTAMP` is a row version in SQL Server (`DATETIME2`
is the date and time type); in MySQL and MariaDB `TIMESTAMP` stores whole seconds only (`DATETIME(6)`
is used instead).

### MongoDB

For an application that keeps its data in MongoDB and has no relational database, add the module next
to the starter:

```xml
<dependency>
    <groupId>io.github.janzanda</groupId>
    <artifactId>groovybase-mongodb</artifactId>
    <version>3.0.0-SNAPSHOT</version>
</dependency>
```

It needs Spring Data MongoDB (for example `spring-boot-starter-data-mongodb`) and uses the database
that one is connected to. Nothing else has to be configured:

```
INFO  c.g.a.GroovyBaseStoreSelector : The application has no DataSource; groovybase keeps its changelog and lock in
      the collections GB_CHANGELOG and GB_LOCK of the MongoDB database demo
```

- The changelog is a collection with one document per script (`_id` is the script identity, for
  example `V:1`), the lock a collection with a single document. Their names are `groovybase.table` and
  `groovybase.lock-table`; MongoDB creates them on the first write.
- The lock works like the JDBC one: it is taken with one atomic `findOneAndUpdate`, renewed by a
  heartbeat, and its expiration is computed from the clock of the MongoDB server.
- Records are written with write concern `majority` and read from the primary.
- Scripts have no `jdbc` variable. Get what you need from the context:
  `ctx.getBean(MongoTemplate)`.
- Without a `PlatformTransactionManager` bean in the application, scripts run without a transaction.

Tested with MongoDB 8.0, both as a replica set and as a standalone server.

An application that has a relational database **and** MongoDB keeps the changelog in the relational
database, unless you set `groovybase.store=mongodb`.

### A local file, for applications without a database

An application with no database at all can keep the changelog in a small embedded database in a local
directory. Add one of the two drivers; groovybase does not bring them itself:

```xml
<dependency>
    <groupId>com.h2database</groupId>
    <artifactId>h2</artifactId>
    <scope>runtime</scope>
</dependency>
```

or `org.xerial:sqlite-jdbc`. If both are present, H2 is used. The file is created in
`groovybase.local-dir`, by default `.groovybase` in the working directory:

```
INFO  c.g.a.GroovyBaseStoreSelector : The application has no DataSource; groovybase keeps its changelog and lock in
      the local H2 database /srv/app/.groovybase/groovybase.mv.db. The file is not shared with other machines, and if
      it is lost all scripts run again; keep it on storage that survives restarts (groovybase.local-dir).
```

The file holds nothing but the two tables of groovybase. Scripts get no `jdbc` variable and run
without a transaction, because the application has no database to run one in.

Know the limits before you rely on it:

- **The file must survive restarts.** If it is lost, groovybase knows nothing about earlier runs and
  executes every script again. In a container, put `groovybase.local-dir` on a volume.
- **It belongs to one machine.** Instances on other machines have their own file, so each of them
  runs the scripts, and the lock does not protect them from each other. For an application that runs
  in several replicas, use a database or MongoDB.
- **Processes on one machine:** SQLite lets several processes share the file, and the lock works
  between them. H2 lets one process open the file; a second one that starts at the same time fails
  (exit code 6).
- **Spring Boot 3 and H2.** Spring Boot 3 configures an in-memory database when H2 and Spring JDBC
  are on the class path and `spring.datasource.url` is not set, and groovybase brings Spring JDBC.
  With H2 added for the local store, the application gets an in-memory `DataSource` and groovybase
  keeps its changelog there (see the next point). Either use SQLite, which Spring Boot does not
  configure on its own, or keep H2 and switch the in-memory database off:

  ```properties
  spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration
  ```

  `groovybase.store=local` also puts the changelog into the file, but the application keeps the
  in-memory database, and scripts get it as their `jdbc` variable and run in its transactions.
- **An in-memory database is not a database to keep a changelog in.** If Spring Boot configures an
  embedded in-memory database for the application (H2 on the class path and no
  `spring.datasource.url`), that is the application's `DataSource`: groovybase puts its
  tables there, they are gone when the process ends, and every script runs on every start. Set
  `groovybase.store=local` in that case. groovybase points it out at every start with a warning in
  the log (`The changelog table GB_CHANGELOG is in an in-memory database (H2). …`); it recognises
  in-memory H2, HSQLDB, Derby and SQLite. Where everything lives in memory on purpose, as in a test,
  the scripts are meant to run every time and the warning can be ignored.

`groovybase.store=local` also works for an application that has a database, if you do not want the
two tables in it. Scripts keep their `jdbc` variable and their transactions there; only the record is
written separately.

## Several databases

An application whose data is spread over several databases (one per tenant, per region, per customer)
usually reaches them through one routing `DataSource`, which picks the database by something it keeps
for the calling thread. Such an application tells groovybase which databases there are, with one bean:

```java
@Bean
MigrationTargetProvider groovyBaseTargets(TenantRegistry tenants, TenantContext context) {
    return () -> tenants.all().stream()
            .map(tenant -> MigrationTarget.of(tenant.code(), tenant.dataSource(),
                    work -> context.runWith(tenant, work)))
            .toList();
}
```

The scripts are then run once for every *target*, one target after another, in the order of the list.
Nothing else changes in the application: no runner of its own, no lock of its own. A target is:

| Part | What it is |
|---|---|
| `name` | What the target is called in the log, the state, the health and the result. Unique, and the same at every start. |
| `dataSource` | The database of the target **itself**, not the routing data source. The changelog and the lock of the target are tables in it (`groovybase.table`, `groovybase.lock-table`). |
| the function | Optional. It gets the work groovybase does for the target and runs it with whatever the application needs set up meanwhile: the routing key of the thread, a tenant, a lease. It must run the work exactly once, before it returns. |

Scripts keep using what they always used: `jdbc`, `tx` and the beans of the application. The function
is what makes those lead to the target. What goes where:

| What | Through |
|---|---|
| The lock: taking it, the heartbeat, releasing it | the `dataSource` of the target |
| The changelog: creating the table, reading it, the record of a failed script, the record of a script [without a transaction](#running-a-script-without-a-transaction), [deleting entries](#changelog-entries-without-a-script) | the `dataSource` of the target |
| What a script does | the `DataSource` of the application, inside the function |
| The record of a successful script that ran in a transaction | that transaction, so the `DataSource` of the application |

The heartbeat runs on a thread of its own, which has no routing key. That is why the lock needs a
data source that leads to the target without one.

The record of a successful script is written by the transaction of the script, so the two commit
together or not at all, as in an application with one database. Whether that transaction really ran
on the target is up to the function. groovybase checks it: after the commit it reads the record
through the `dataSource` of the target. If the record is not there, the script ran somewhere else; the
target fails (`ERROR`, [exit code](#exit-codes) 6) and the message says so.

One run goes like this:

1. The [dependencies](#waiting-for-dependencies) are waited for, once.
2. The provider is asked for the targets, once.
3. For every target: the function is called, and inside it groovybase takes the lock of the target,
   reads its changelog, runs what is to be run there and releases the lock.
4. The application becomes [ready](#readiness-and-health) when the last target has finished.

A database that is added to the list later gets every script on the next start. An empty list is a
successful run that executes nothing, with a warning in the log.

### When a target fails

A target fails for the same reasons a run fails: a script throws, an executed script was modified,
the lock is held by another instance for too long, the lock is lost. It also fails when its function
or its `dataSource` throws.

| `groovybase.targets.on-failure` | The targets behind the one that failed |
|---|---|
| `stop` (default) | are not run. |
| `continue` | are run. |

The run fails either way, and `fail-action` and the [exit code](#exit-codes) follow the first target
that failed. The next start goes through all targets again: the ones that are up to date have nothing
to do, the one that failed retries its script, the ones that were not run catch up.

A script that failed on one target **has been executed on the targets before it**. If what made it
fail lies outside the script (the data of that target, a missing dependency), put that right and start
again. If the script itself has to be repaired, its changed file is a script that was
[modified after its execution](#7-do-not-edit-a-script-that-has-been-executed) on every target that
executed it, and the run stops at the first of them. Give the script the checksum it was executed with
as `validChecksum` in the master file, see
[Repairing a script that has been executed](#repairing-a-script-that-has-been-executed): the targets
that executed the earlier content leave the script alone, the target where it failed retries it, and
the targets behind it get the repaired one.

### State, log and the variable `target`

- `MigrationStateHolder.get()` is the state of the run as a whole, with the scripts of all targets
  counted together. `MigrationStateHolder.targets()` has the state of every target by its name; a
  target that was not run is `PENDING`.
- The health indicator shows the same under the detail `targets`.
- `MigrationResult.targets()` has the result of every target that was run. In the result of the run
  as a whole a script is named with its target: `tenant-a: 1.0/init-roles.groovy`.
- Every line logged while a target is run carries the name of the target in the logging context (MDC)
  under `groovybase.target`: the lines of groovybase, of the scripts and of the heartbeat of the lock.
  Add `%X{groovybase.target}` to the log pattern to see it. groovybase also logs a line when it starts
  a target and one when the target has finished.
- A script sees its target as the variable `target`: `target.name()`, `target.dataSource()`. The
  variable is not defined in an application without targets.

### What targets do not do

- The changelog and the lock of a target are always tables in its database. `groovybase.store` must be
  `auto` or `jdbc`, and an application that also declares a `ChangelogRepository`, a `MigrationLock`
  or a `GroovyBaseStore` bean does not start.
- Targets are run one after another, on one thread.
- The list of targets is read once per run. A database that appears while the application runs gets
  its scripts on the next start.
- The scripts and their order are the same for every target. A script that must not do anything on
  some of them decides that itself, from `target.name()` or from what it finds in the database.
- An application that declares a `GroovyBaseRunner` bean of its own has to create it with the
  constructor that takes the `MigrationTargetProvider`. With a runner that was created without the
  provider the application does not start, because the targets would be left out without a word.
- Tested with plain JDBC transactions on H2 and PostgreSQL, and with JPA on H2.

## Waiting for dependencies

Scripts often need other systems: a script that calls the identity service fails while that service
is still starting. groovybase can wait for such systems before it runs anything.

### Where the dependencies are configured

The list of dependencies is part of the configuration of your application. There is no separate
file for it: it is the property `groovybase.dependencies`, next to the other `groovybase.*`
properties, and it goes wherever the application keeps its Spring Boot configuration (see
[Where the properties go](#where-the-properties-go)). The example below is a fragment of
`src/main/resources/application.yml`:

```yaml
groovybase:
  dependencies-timeout: 5m          # for all dependencies together
  dependencies-on-timeout: fail     # or: skip
  dependencies:
    - type: http                    # first dependency: an HTTP endpoint
      name: identity-service
      url: http://identity:8080/actuator/health/readiness
      expected-status: 200
      timeout: 5s                   # of one attempt
      retry:
        initial-interval: 1s
        multiplier: 2.0
        max-interval: 30s
    - type: tcp                     # second dependency: a TCP port
      host: rabbitmq
      port: 5672
```

Only `type` and the address (`url`, or `host` and `port`) have to be given. `name` is optional, and
the remaining keys of the example are written out with their default values, so they can be left
out, as the second entry shows.

The same list in `application.properties`:

```properties
groovybase.dependencies-timeout=5m
groovybase.dependencies-on-timeout=fail
groovybase.dependencies[0].type=http
groovybase.dependencies[0].name=identity-service
groovybase.dependencies[0].url=http://identity:8080/actuator/health/readiness
groovybase.dependencies[1].type=tcp
groovybase.dependencies[1].host=rabbitmq
groovybase.dependencies[1].port=5672
```

and as environment variables, for example of a container:

```
GROOVYBASE_DEPENDENCIES_TIMEOUT=5m
GROOVYBASE_DEPENDENCIES_0_TYPE=tcp
GROOVYBASE_DEPENDENCIES_0_HOST=rabbitmq
GROOVYBASE_DEPENDENCIES_0_PORT=5672
```

### What the keys mean

For the wait as a whole:

| Key | Default | Meaning |
|---|---|---|
| `dependencies` | empty | The systems to wait for, one entry each. With an empty list and no [check of your own](#your-own-checks), groovybase waits for nothing. |
| `dependencies-timeout` | `5m` | How long groovybase waits for **all** entries together, counted from the first check. |
| `dependencies-on-timeout` | `fail` | What happens when that time is over and an entry is still not available: `fail` or `skip`, see [below](#what-happens-at-startup). |

For one entry of the list:

| Key | For type | Default | Meaning |
|---|---|---|---|
| `type` | | *(required)* | `http` or `tcp`: how the entry is checked. |
| `name` | both | the URL, or `host:port` | A label for the log messages. It has no other effect. |
| `url` | `http` | *(required)* | An absolute `http://` or `https://` address. groovybase sends a `GET` to it. |
| `expected-status` | `http` | `200` | The entry is available when the response has exactly this status. The body is not read and redirects are not followed, so a `302` is not a `200`. |
| `host`, `port` | `tcp` | *(required)* | The entry is available when a TCP connection to this address can be opened. Nothing is sent. |
| `timeout` | both | `5s` | Time limit of **one** attempt. An attempt that takes longer counts as failed. |
| `retry.initial-interval` | both | `1s` | Pause after the first failed attempt. |
| `retry.multiplier` | both | `2.0` | Every further pause is the previous one multiplied by this. |
| `retry.max-interval` | both | `30s` | No pause is longer than this. |

With the default `retry` values an entry is tried again after 1 s, 2 s, 4 s, 8 s and 16 s, and from
then on every 30 s.

### What happens at startup

1. The application starts as usual. When it has started, and before groovybase takes the lock,
   every entry is checked.
2. An entry that is not available is tried again after its `retry` pause. An entry that was
   available once is not checked again. The checks run one after the other, so an entry that does
   not answer holds the others back for up to its `timeout`.
3. As soon as every entry has been available, groovybase goes on: it takes the lock and runs the
   scripts.
4. If `dependencies-timeout` passes first, `dependencies-on-timeout` decides:

   | Value | Effect |
   |---|---|
   | `fail` (default) | The run fails, as it does when a script fails. In mode `auto`, `groovybase.fail-action` decides what happens to the application, and by default it exits with code 3. In mode `run-once` the JVM exits with code 3. |
   | `skip` | **No script is executed in this start.** The application goes on and becomes ready, and the scripts are tried again on the next start. |

While groovybase waits, the application is not ready (with the default `block-readiness=true`), and
the [health indicator](#readiness-and-health) reports `state: running` with
`phase: WAITING_FOR_DEPENDENCIES`.

The log shows the wait. Here the identity service came up a few seconds after the application:

```
Waiting for 2 dependencies (timeout PT5M): [identity-service, rabbitmq:5672]
Dependency 'identity-service' is not available yet (java.net.ConnectException), retrying
Dependency 'rabbitmq:5672' is available (rabbitmq:5672 accepts connections)
Dependency 'identity-service' is available (HTTP 200 from http://identity:8080/actuator/health/readiness)
All dependencies are available after 7169 ms
```

and this is a timeout with `skip`:

```
groovybase executed nothing: Dependencies not available within PT5M: 'identity-service' (java.net.ConnectException). The scripts will be tried again on the next start.
```

Things to know:

- The wait takes place on **every** start, also when every script has been executed already: what
  is left to do is known only once the lock is held. With the default `fail` and the default
  `fail-action`, an application whose dependency is down therefore exits with code 3 even if it has
  no new script. Only an application without any script waits for nothing.
- Dependencies are checked before the run and not afterwards. groovybase does not watch them while
  the scripts run.
- `http` sends a plain `GET`; it cannot send credentials or other headers. For anything else, such
  as an endpoint that needs authentication or a query to a database, write a check of your own.

### Your own checks

A check of your own is a bean:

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
Such beans are checked together with the entries of the configuration, within the same
`dependencies-timeout`, and are retried with the default pauses unless they override `retryPolicy()`.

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

In an application with [several databases](#several-databases) these are the state and the details
of the run as a whole, and the detail `targets` has the same details for every target, by its name.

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
| 2 | A script that is executed once was modified after its execution. |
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

### Where the properties go

groovybase has no configuration file of its own. Its settings are ordinary Spring Boot configuration
properties of **the application that has the starter on its class path**, and they are written
wherever the rest of that application's configuration is. Usually that is
`src/main/resources/application.yml`:

```yaml
groovybase:
  lock-timeout: 10m
  transactional: false
```

or `src/main/resources/application.properties`:

```properties
groovybase.lock-timeout=10m
groovybase.transactional=false
```

All properties have the prefix `groovybase`. The tables below leave it out: the row `lock-timeout`
is the property `groovybase.lock-timeout`. The properties are described in the configuration
metadata, so IDEs offer completion.

Every other place Spring Boot reads configuration from works as well. That is how a value is changed
for one environment without building the application again:

| Place | Example |
|---|---|
| Configuration file inside the application | `src/main/resources/application.yml`, or a profile-specific `application-prod.yml` |
| Configuration file outside the application | an `application.yml` in the directory the application is started from |
| Environment variable | `GROOVYBASE_MODE=run-once`, `GROOVYBASE_DEPENDENCIES_TIMEOUT=10m` |
| Command line argument | `java -jar app.jar --groovybase.dependencies-timeout=10m` |
| JVM system property | `java -Dgroovybase.dependencies-timeout=10m -jar app.jar` |
| Test | `@SpringBootTest(properties = "groovybase.fail-action=exception")` |

When a property is set in several places, Spring Boot's usual order decides; a command line
argument, for example, wins over a configuration file.

One setting is not a property: whether a single script runs in a transaction is written in the
script file itself, see [Running a script without a transaction](#running-a-script-without-a-transaction).

### When and where they take effect

- **At startup.** The properties are read and validated while the application starts. A value that
  is not allowed, such as a `lock-ttl` under 3 seconds or a dependency without an address, stops the
  startup, and the error report says what is wrong. groovybase does not watch the configuration
  afterwards: a changed value takes effect the next time the application starts.
- **In one instance.** The properties configure the application instance that reads them. They are
  not stored with the changelog, and the instances of a cluster do not pass them to each other.
  Instances that are to share one changelog and one lock therefore need the same `store`, `table`
  and `lock-table`.
- **Not always all of them.** Some properties matter only in one mode or with one store; the column
  *Applies* says when. With `enabled=false` or `mode=off` none of the others has any effect.

### Properties

| Property | Default | Description | Applies |
|---|---|---|---|
| `enabled` | `true` | Master switch. | always |
| `mode` | `auto` | `auto`, `run-once` or `off`. See [Modes](#modes-auto-run-once-off). | always |
| `master-file` | `classpath:/groovybase/master.xml` | XML file that lists the scripts in the order of execution; the only source of scripts. A location with a prefix, `classpath:` or `file:`. See [Master file](#master-file) and [Security](#security). | always |
| `store` | `auto` | Where the changelog and the lock are kept: `auto`, `jdbc`, `mongodb` or `local`. See [Where the changelog is kept](#where-the-changelog-is-kept). | always |
| `local-dir` | `.groovybase` | Directory of the local H2 or SQLite database. Must survive restarts. | store `local`, also when `auto` chooses it |
| `table` | `GB_CHANGELOG` | Changelog table, in MongoDB the collection. A plain identifier, optionally `SCHEMA.TABLE`. | every store |
| `lock-table` | `GB_LOCK` | Lock table, in MongoDB the collection. | every store |
| `lock-timeout` | `5m` | How long to wait for the lock held by another instance. See [Running in a cluster](#running-in-a-cluster). | always |
| `lock-ttl` | `60s` | After this time without renewal a lock may be taken over. At least 3 s. | always |
| `checksum-mismatch` | `fail` | `fail` or `warn` when a script that is executed once was modified after its execution. | always |
| `orphaned-entries` | `keep` | `keep` or `delete` changelog entries that have no script any more. See [Changelog entries without a script](#changelog-entries-without-a-script). | always |
| `targets.on-failure` | `stop` | `stop` or `continue` with the remaining targets when a target fails. See [Several databases](#several-databases). | applications with a `MigrationTargetProvider` bean |
| `transactional` | `true` | Whether scripts run in a transaction unless they say otherwise with a [directive](#running-a-script-without-a-transaction). | scripts without a directive |
| `block-readiness` | `true` | Refuse traffic until the scripts have finished. See [Readiness and health](#readiness-and-health). | mode `auto` |
| `fail-action` | `exit` | `exit`, `stay-unready`, `exception` or `error` when a run fails. | mode `auto` |
| `trigger-event` | `org.springframework.boot.context.event.ApplicationReadyEvent` | Event class that starts the scripts. | mode `auto` |
| `dependencies[]` | *(none)* | Dependencies to wait for, see below and [Waiting for dependencies](#waiting-for-dependencies). | modes `auto` and `run-once` |
| `dependencies-timeout` | `5m` | Total time to wait for all dependencies. | when there is a dependency |
| `dependencies-on-timeout` | `fail` | `fail`, or `skip` the scripts until the next start. | when there is a dependency |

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

- **Scripts come from the classpath by default.** The default master file is
  `classpath:/groovybase/master.xml`, and the relative paths in it stay inside the application
  artifact, so nothing outside it is loaded or executed.
- **A master file or a script outside the application artifact is a door.** A master file with a
  `file:` location, and every `file:` path inside a master file, is read from the file system at
  startup. **Anyone who can write there can run arbitrary code with the application's privileges** -
  that is remote code execution by design. Use such a location only for a read-only mount whose
  content you control as strictly as the application image, and never point it at a directory that
  is writable by the application, by other containers or by users. groovybase reads these files
  without any further check and without a warning.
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

- With an in-memory test database (H2, HSQLDB) groovybase logs the warning
  `The changelog table GB_CHANGELOG is in an in-memory database …` when the test context starts. In a
  test that is what you want: the database is new for every run, and so the scripts run every time.

- To keep groovybase out of a test altogether, set `groovybase.enabled=false`.

## Extending

Every bean of the auto-configuration is replaced by declaring a bean of the same type:

| Type | Purpose |
|---|---|
| `DependencyCheck` | Additional dependency checks (any number of beans). |
| `ScriptExecutor` | Support for another script language, selected by file extension. Only Groovy is provided. |
| `ScriptLocator` | Where scripts come from, in place of the master file. It returns them in the order in which they are to run. |
| `ScriptBindingsFactory` | The variables available to scripts. The variables `lock` and `target` are added to them by groovybase. |
| `ChangelogRepository`, `MigrationLock` | Storage of the changelog and the lock, see below. |
| `MigrationTargetProvider` | The databases to run the scripts on, see [Several databases](#several-databases). There is no such bean by default. |
| `ExitHandler` | How the application is ended (`run-once`, `fail-action=exit`). |

To keep the changelog somewhere groovybase does not support yet (another document store, a key-value
store), declare a `ChangelogRepository` and a `MigrationLock` bean; the module `groovybase-mongodb` is
an example of both.

- A repository that is not in the database the scripts' transactions run on returns `false` from
  `joinsScriptTransaction()`; its records are then written after the script has finished.
- `HeartbeatMigrationLock` implements waiting for the lock, the heartbeat and noticing that the lock
  was lost. A subclass provides four atomic operations on its record: create it, take it if it is
  free or expired, renew it, release it. Use the clock of the store for the expiration.

The module `groovybase-core` has no Spring Boot dependency; `GroovyBaseRunner` can be assembled and
called by hand.

## Public API and versions

An application may rely on:

- the configuration properties `groovybase.*`, the format of the [master file](#master-file), the
  header directives and the [variables](#variables-available-in-a-script) of a script, the exit codes
  of `run-once`, and the names and columns of the tables (collections) of the changelog and the lock;
- every `public` or `protected` class, method and field in the packages `cz.groovybase` of the three
  modules, except what carries the annotation `@cz.groovybase.Internal`. The annotation marks what is
  public only because another package of groovybase uses it; it may change in any release.

The version is `GENERATION.MINOR.PATCH`:

| Part | Raised when | What it means for the application |
|---|---|---|
| `GENERATION` | groovybase is built for another generation of Spring Boot | A line of its own, see [Spring Boot 3 and Spring Boot 4](#spring-boot-3-and-spring-boot-4). |
| `MINOR` | features are added | The only kind of release in which something of the above may change incompatibly. Every such change is listed under "Breaking changes" in [CHANGELOG.md](CHANGELOG.md), with what to do about it. |
| `PATCH` | something is fixed | Nothing of the above changes incompatibly. |

The first number is taken by the generation of Spring Boot, so a breaking change cannot raise it the
way semantic versioning does it; it raises the second one.

The build checks the Java part of this. `mvn verify` compares the public classes of every module with
the last release of the line (with [japicmp](https://siom79.github.io/japicmp/), the property
`api.baseline` in `pom.xml` is that release) and fails when a class, a method or a field was removed or
made less accessible, when a signature changed, or when an interface got a new abstract method. A
breaking change that is made on purpose is named in the `<excludes>` of that check and described in
`CHANGELOG.md`; the build still fails for any other. Until the first release there is nothing to
compare with, and the check is switched off (`api.check.skip`).

## Limitations

- No rollback of scripts and no undo scripts.
- Groovy only (the script language is behind an interface, other languages are not implemented).
- The changelog and the lock are stored in a relational database, in MongoDB or in a local H2 or
  SQLite file. The local file is for a single machine.
- Scripts work with one `DataSource` bean, the application's single (or `@Primary`) one. Several
  databases are supported where that data source routes to them, as
  [targets](#several-databases): one after another, with the changelog and the lock in tables of each
  database, and with the same scripts for all of them.
- A [master file](#master-file) names every script: there is no wildcard and no include of a whole
  directory.
- A script is identified by its path, so it cannot be renamed or moved without being executed again.
- Not every database is covered by the test suite: Oracle, SQL Server and Db2 are not. The table in
  [Relational databases](#relational-databases) says what was tested and how.
- Verified with the Groovy version managed by Spring Boot 3.5 (Groovy 4.0).
- Compiled for Java 17 (`--release 17`); the test suite was run on Java 21.

## Building

```
export JAVA_HOME=/path/to/jdk-21
mvn clean install
```

The build runs unit tests and integration tests. Tests against PostgreSQL, MySQL, MariaDB and MongoDB
use Testcontainers and are skipped when Docker is not available; the tests against H2, HSQLDB and
SQLite always run.

Spring Boot 3.5 manages Groovy 4 already; `mvn -Pgroovy4 clean install` only pins Groovy 4.0.33.

The workflow in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) builds every push and pull
request with Docker available, and fails when a test was skipped
([`.github/scripts/require-no-skipped-tests.sh`](.github/scripts/require-no-skipped-tests.sh)), so the
tests against the databases cannot be left out unnoticed.

| Module | Content |
|---|---|
| `groovybase-core` | Script model, master file, checksum, planner, JDBC changelog and lock, schema scripts, dependency checks, runner. Spring Framework only. |
| `groovybase-mongodb` | Changelog and lock in MongoDB. Optional; MongoDB Java driver only. |
| `groovybase-spring-boot-starter` | Configuration properties, auto-configuration, choice of the store, readiness, health indicator, `run-once` mode. |

## License

groovybase is licensed under the [Apache License, Version 2.0](LICENSE). It is free to use, modify and
distribute, in non-commercial and commercial projects alike, under the conditions of the license.
