# Changelog

Changes of groovybase that an application can notice. groovybase has two lines with the same content:
4.x for Spring Boot 4 (branch `main`) and 3.x for Spring Boot 3 (branch `spring-boot-3`). An entry
applies to both lines unless it says otherwise.

What an application may rely on, and what the parts of a version mean, is in
[Public API and versions](README.md#public-api-and-versions) of the README.

## Unreleased

Nothing yet.

## 4.0.0 and 3.0.0 (2 December 2026)

The first release. For applications that were built against a snapshot, this section lists what
changed between the snapshots.

### Breaking changes

Since the first snapshots called `4.0.0-SNAPSHOT` and `3.0.0-SNAPSHOT` (1 December 2026):

- **Logger names of scripts.** The directories of a script's path are levels of its logger name now.
  The script `1.0/init-roles.groovy` logs as `groovybase.script.1_0.init-roles`; it was
  `groovybase.script.1_0/init-roles`. A log level that is set for a logger with `/` in its name has to
  be set for the new name.
- **The store is chosen when the scripts are about to run.** The beans `GroovyBaseStore`,
  `ChangelogRepository`, `MigrationLock`, `GroovyBaseScriptSupport`, `ScriptBindingsFactory` and
  `GroovyBaseRunner` of the auto-configuration are lazy: they are created at the trigger event, not
  while the application context is being built. A store that cannot be used
  (`groovybase.store=mongodb` in an application without MongoDB, for example) is therefore reported
  at the trigger event. With the default trigger the
  application still fails to start. With `groovybase.trigger-event` the exception goes to whoever
  publishes that event, and the application stays not ready.
- **`RunnerSettings.transactional()` of the starter's bean** is the value of
  `groovybase.transactional`. It used to be `false` in an application without a transaction manager.
  Scripts run as before: without a transaction where there is none to use; the runner decides it when
  it runs a script.
- **`RunnerSettings` has a sixth component, `orphanedEntries`.** The constructor with five arguments
  is kept. Code that takes the record apart with a record pattern has to name the new component.
- **`MigrationResult` has an eighth component, `targets`**, empty for a run without targets. The
  constructor with seven arguments is kept; a record pattern has to name the new component.
- **`MigrationScript` has a tenth component, `validChecksums`**, empty unless the master file gives
  the script `validChecksum`. The constructor with nine arguments is kept; a record pattern has to
  name the new component.
- **Classes that are not public API any more**, marked with `@cz.groovybase.Internal`:
  `DatabasePlatform`, `JdbcSchema`, `JdbcTables`, `LocalDatabase`, `MigrationPlan`,
  `MigrationPlanner`, `PlannedScript`, `Checksums`, `ScriptDirectives`, `GroovyBaseTrigger`,
  `ReadinessGate` and `GroovyBaseRunOnceEnvironmentPostProcessor`.

Earlier, in the snapshots called `0.1.0-SNAPSHOT`:

- **The version** went from `0.1.0-SNAPSHOT` to `4.0.0-SNAPSHOT` (Spring Boot 4) and `3.0.0-SNAPSHOT`
  (Spring Boot 3).
- **`MigrationScript.of` takes a fourth argument**, `boolean repeatable`, and its first argument is
  the path of the script. `MigrationScript.ofPath`, the record component `version`, `ScriptName`,
  `ScriptVersion`, `ScriptOrder`, `ResourceScriptLocator` and `ScriptLocator.order()` were removed.
- **The master file is the only source of scripts.** `groovybase.locations` and
  `groovybase.external-dir` were removed; see "Scripts outside the application artifact" in the
  README for what replaces the latter.
- **A script is identified by its path**, whatever its file name is. The column `SCRIPT_VERSION` of
  the changelog is not used any more; a table that still has it keeps working.

### Added

- **Several databases in one application** (`cz.groovybase.targets`). An application that declares a
  `MigrationTargetProvider` bean gets the scripts run once for every `MigrationTarget` it lists: a
  name, the `DataSource` of that database and, optionally, a function that sets up the routing of the
  application around the run. Every target has its own changelog and its own lock, in tables of its
  own database, reached without the context of the calling thread. See "Several databases" in the
  README. What comes with it:
  - `groovybase.targets.on-failure` (`stop`, the default, or `continue`);
  - `MigrationResult.targets()` with a `TargetResult` per target, `MigrationStateHolder.targets()`,
    `setTargets` and `setTarget`, and the detail `targets` of the health indicator;
  - the script variable `target`, and the name of the target in the logging context (MDC) under
    `groovybase.target`;
  - a constructor of `GroovyBaseRunner` that takes a `MigrationTargetProvider` and `TargetSettings`,
    for whoever assembles the runner by hand, and `GroovyBaseRunner.hasTargets()`, which says whether
    a runner was created that way;
  - `JdbcChangelogRepository.find(String)`, the entry of one script.
  An application without such a bean is run as before. An application that has such a bean and a
  `GroovyBaseRunner` bean of its own that was created without the provider does not start.
- **`validChecksum` in the master file**, for a script that had to be repaired after it was executed:
  `<include file="…" validChecksum="…"/>` lists the checksums of its earlier contents. Where the
  changelog says the script was executed successfully with one of them, the script is up to date; it
  is not executed again and is not reported as modified. See "Repairing a script that has been
  executed" in the README. In Java: `MigrationScript.validChecksums()` and `withValidChecksums`.
- **The variable `lock` in scripts** (`cz.groovybase.lock.ScriptLock`): `lock.isValid()` and
  `lock.ensureHeld()`, which throws `LockLostException`. A script that runs without a transaction can
  stop between its steps once the lock of the run is lost; a run that such an exception ends is
  reported as `LOCK_LOST`, and the script is not recorded as executed. A variable called `lock` that
  the application's `ScriptBindingsFactory` provides is kept.
- **`groovybase.orphaned-entries`** (`keep`, the default, or `delete`): what happens to changelog
  entries whose script is not listed any more. `delete` removes them after the lock was taken.
- **`ChangelogRepository.delete(Collection<String>)`**, a default method that throws
  `UnsupportedOperationException`. The repositories of groovybase implement it. With a repository
  that does not, `orphaned-entries=delete` logs a warning and the entries stay.
- **`GroovyBaseRunner.requireExecutors`**, the check that every script has an executor, for whoever
  creates the runner late.
- **A compatibility check of the public API** in the build, and this file.

### Changed

- groovybase does not make Spring create the `DataSource`, the transaction manager or its own store
  before the trigger event.
- A script in a language that no executor runs is still refused while the application context is being
  built; the check moved from the runner to the script catalog.
- The message about changelog entries without a script names `groovybase.orphaned-entries`.
- What the heartbeat of a lock logs carries the logging context (MDC) of the thread that took the lock.
- The message about a script that was modified after its execution names `validChecksum`.
