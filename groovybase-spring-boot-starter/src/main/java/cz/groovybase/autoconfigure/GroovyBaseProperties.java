package cz.groovybase.autoconfigure;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import cz.groovybase.runner.ChecksumMismatchPolicy;
import cz.groovybase.runner.DependencyTimeoutAction;
import cz.groovybase.runner.OrphanedEntriesAction;
import cz.groovybase.targets.TargetFailureAction;

/**
 * Configuration of groovybase.
 */
@ConfigurationProperties(prefix = "groovybase")
@Validated
public class GroovyBaseProperties {

    /** Where the master file is looked for unless configured otherwise. */
    public static final String DEFAULT_MASTER_FILE = "classpath:/groovybase/master.xml";

    private static final String TABLE_NAME = "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?";

    /**
     * Whether groovybase is enabled.
     */
    private boolean enabled = true;

    /**
     * How scripts are run: 'auto' runs them inside the application after it has started, 'run-once'
     * starts the application without a web server, runs them and exits with an exit code, 'off'
     * disables them.
     */
    @NotNull
    private GroovyBaseMode mode = GroovyBaseMode.AUTO;

    /**
     * Master file: an XML file that lists the scripts, and other master files, in the order in which
     * they are executed, with paths relative to itself. It is the only source of scripts. A location
     * with a prefix, classpath: or file:. SECURITY: whoever can write to a master file outside the
     * application, or to a script it lists, can execute arbitrary code inside the application.
     */
    @NotBlank
    private String masterFile = DEFAULT_MASTER_FILE;

    /**
     * Where the changelog and the lock are kept: 'auto' uses the database of the application if it
     * has a DataSource, otherwise MongoDB (with the module groovybase-mongodb), otherwise a local
     * embedded database; 'jdbc', 'mongodb' and 'local' force one of them.
     */
    @NotNull
    private StoreType store = StoreType.AUTO;

    /**
     * Directory of the local embedded database (H2 or SQLite) that is used when the application has
     * no database, or with store 'local'. It must survive restarts of the application.
     */
    @NotBlank
    private String localDir = ".groovybase";

    /**
     * Name of the table (in MongoDB, of the collection) that records executed scripts. Created
     * automatically.
     */
    @NotBlank
    @Pattern(regexp = TABLE_NAME, message = "must be a plain SQL identifier, optionally schema-qualified")
    private String table = "GB_CHANGELOG";

    /**
     * Name of the table (in MongoDB, of the collection) that holds the cluster lock. Created
     * automatically.
     */
    @NotBlank
    @Pattern(regexp = TABLE_NAME, message = "must be a plain SQL identifier, optionally schema-qualified")
    private String lockTable = "GB_LOCK";

    /**
     * How long to wait for the lock while another instance is running the scripts.
     */
    @NotNull
    private Duration lockTimeout = Duration.ofMinutes(5);

    /**
     * Time after which a lock that is no longer renewed by its owner (a crashed instance) may be
     * taken over. The owner renews it three times per this period.
     */
    @NotNull
    private Duration lockTtl = Duration.ofSeconds(60);

    /**
     * What to do when a script that is executed once was modified after its execution: 'fail' the
     * run or only 'warn'.
     */
    @NotNull
    private ChecksumMismatchPolicy checksumMismatch = ChecksumMismatchPolicy.FAIL;

    /**
     * What to do with changelog entries that have no script any more, because the script was taken
     * off the master file, moved or renamed: 'keep' them and mention them in the log at every start,
     * or 'delete' them from the changelog.
     */
    @NotNull
    private OrphanedEntriesAction orphanedEntries = OrphanedEntriesAction.KEEP;

    /**
     * Whether the application reports that it refuses traffic (readiness) until the scripts have
     * finished.
     */
    private boolean blockReadiness = true;

    /**
     * What to do with the application when a run fails in mode 'auto': 'exit' shuts it down with a
     * non-zero exit code, 'stay-unready' keeps it running but not ready, 'exception' and 'error'
     * throw a GroovyBaseFailedException or a GroovyBaseFailedError, which fails the startup.
     */
    @NotNull
    private FailAction failAction = FailAction.EXIT;

    /**
     * Whether every script runs in its own transaction. A script can override this in its header
     * with '// groovybase: transactional=false'.
     */
    private boolean transactional = true;

    /**
     * Class of the application event that starts the scripts in mode 'auto'.
     */
    @NotBlank
    private String triggerEvent = "org.springframework.boot.context.event.ApplicationReadyEvent";

    /**
     * Dependencies that must be available before the scripts run.
     */
    private List<@Valid Dependency> dependencies = new ArrayList<>();

    /**
     * Total time to wait for all dependencies.
     */
    @NotNull
    private Duration dependenciesTimeout = Duration.ofMinutes(5);

    /**
     * What to do when the dependencies do not become available in time: 'fail' the run, or 'skip'
     * it (no script is executed now, they are tried again on the next start).
     */
    @NotNull
    private DependencyTimeoutAction dependenciesOnTimeout = DependencyTimeoutAction.FAIL;

    /**
     * Runs over several databases, in an application that has a MigrationTargetProvider bean.
     */
    @Valid
    private final Targets targets = new Targets();

    public boolean isEnabled() {
        return this.enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public GroovyBaseMode getMode() {
        return this.mode;
    }

    public void setMode(GroovyBaseMode mode) {
        this.mode = mode;
    }

    public String getMasterFile() {
        return this.masterFile;
    }

    public void setMasterFile(String masterFile) {
        this.masterFile = masterFile;
    }

    public StoreType getStore() {
        return this.store;
    }

    public void setStore(StoreType store) {
        this.store = store;
    }

    public String getLocalDir() {
        return this.localDir;
    }

    public void setLocalDir(String localDir) {
        this.localDir = localDir;
    }

    public String getTable() {
        return this.table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public String getLockTable() {
        return this.lockTable;
    }

    public void setLockTable(String lockTable) {
        this.lockTable = lockTable;
    }

    public Duration getLockTimeout() {
        return this.lockTimeout;
    }

    public void setLockTimeout(Duration lockTimeout) {
        this.lockTimeout = lockTimeout;
    }

    public Duration getLockTtl() {
        return this.lockTtl;
    }

    public void setLockTtl(Duration lockTtl) {
        this.lockTtl = lockTtl;
    }

    public ChecksumMismatchPolicy getChecksumMismatch() {
        return this.checksumMismatch;
    }

    public void setChecksumMismatch(ChecksumMismatchPolicy checksumMismatch) {
        this.checksumMismatch = checksumMismatch;
    }

    public OrphanedEntriesAction getOrphanedEntries() {
        return this.orphanedEntries;
    }

    public void setOrphanedEntries(OrphanedEntriesAction orphanedEntries) {
        this.orphanedEntries = orphanedEntries;
    }

    public boolean isBlockReadiness() {
        return this.blockReadiness;
    }

    public void setBlockReadiness(boolean blockReadiness) {
        this.blockReadiness = blockReadiness;
    }

    public FailAction getFailAction() {
        return this.failAction;
    }

    public void setFailAction(FailAction failAction) {
        this.failAction = failAction;
    }

    public boolean isTransactional() {
        return this.transactional;
    }

    public void setTransactional(boolean transactional) {
        this.transactional = transactional;
    }

    public String getTriggerEvent() {
        return this.triggerEvent;
    }

    public void setTriggerEvent(String triggerEvent) {
        this.triggerEvent = triggerEvent;
    }

    public List<Dependency> getDependencies() {
        return this.dependencies;
    }

    public void setDependencies(List<Dependency> dependencies) {
        this.dependencies = dependencies;
    }

    public Duration getDependenciesTimeout() {
        return this.dependenciesTimeout;
    }

    public void setDependenciesTimeout(Duration dependenciesTimeout) {
        this.dependenciesTimeout = dependenciesTimeout;
    }

    public DependencyTimeoutAction getDependenciesOnTimeout() {
        return this.dependenciesOnTimeout;
    }

    public void setDependenciesOnTimeout(DependencyTimeoutAction dependenciesOnTimeout) {
        this.dependenciesOnTimeout = dependenciesOnTimeout;
    }

    public Targets getTargets() {
        return this.targets;
    }

    @AssertTrue(message = "lock-timeout and dependencies-timeout must not be negative")
    boolean isTimeoutsNotNegative() {
        return (this.lockTimeout == null || !this.lockTimeout.isNegative())
                && (this.dependenciesTimeout == null || !this.dependenciesTimeout.isNegative());
    }

    @AssertTrue(message = "lock-ttl must be at least 3 seconds")
    boolean isLockTtlLongEnough() {
        return this.lockTtl == null || this.lockTtl.compareTo(Duration.ofSeconds(3)) >= 0;
    }

    /**
     * Settings of a run over the targets of a MigrationTargetProvider.
     */
    public static class Targets {

        /**
         * What to do with the targets that have not been run yet when a target fails: 'stop' does not
         * run them, 'continue' runs them all. The run fails either way.
         */
        @NotNull
        private TargetFailureAction onFailure = TargetFailureAction.STOP;

        public TargetFailureAction getOnFailure() {
            return this.onFailure;
        }

        public void setOnFailure(TargetFailureAction onFailure) {
            this.onFailure = onFailure;
        }
    }

    /**
     * Kind of a dependency check.
     */
    public enum DependencyType {

        /** GET request to 'url' must return 'expected-status'. */
        HTTP,

        /** TCP connection to 'host':'port' must be accepted. */
        TCP
    }

    /**
     * One dependency to wait for.
     */
    public static class Dependency {

        /**
         * Kind of the check: 'http' or 'tcp'.
         */
        @NotNull
        private DependencyType type;

        /**
         * Name used in log messages. Defaults to the URL or host:port.
         */
        private String name;

        /**
         * URL to request (type 'http'), typically a health endpoint.
         */
        private String url;

        /**
         * HTTP status that means the dependency is available (type 'http').
         */
        @Min(100)
        @Max(599)
        private int expectedStatus = 200;

        /**
         * Host to connect to (type 'tcp').
         */
        private String host;

        /**
         * Port to connect to (type 'tcp').
         */
        @Min(1)
        @Max(65535)
        private Integer port;

        /**
         * Timeout of a single attempt.
         */
        @NotNull
        private Duration timeout = Duration.ofSeconds(5);

        /**
         * Pauses between attempts.
         */
        @Valid
        @NotNull
        private Retry retry = new Retry();

        public DependencyType getType() {
            return this.type;
        }

        public void setType(DependencyType type) {
            this.type = type;
        }

        public String getName() {
            return this.name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getUrl() {
            return this.url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public int getExpectedStatus() {
            return this.expectedStatus;
        }

        public void setExpectedStatus(int expectedStatus) {
            this.expectedStatus = expectedStatus;
        }

        public String getHost() {
            return this.host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public Integer getPort() {
            return this.port;
        }

        public void setPort(Integer port) {
            this.port = port;
        }

        public Duration getTimeout() {
            return this.timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }

        public Retry getRetry() {
            return this.retry;
        }

        public void setRetry(Retry retry) {
            this.retry = retry;
        }

        @AssertTrue(message = "type 'http' requires an absolute http(s) 'url', type 'tcp' requires 'host' and 'port'")
        boolean isTargetComplete() {
            if (this.type == DependencyType.HTTP) {
                return this.url != null && this.url.matches("(?i)https?://[^\\s/]+.*");
            }
            if (this.type == DependencyType.TCP) {
                return this.host != null && !this.host.isBlank() && this.port != null;
            }
            return true;
        }

        @AssertTrue(message = "timeout must be positive")
        boolean isTimeoutPositive() {
            return this.timeout == null || (!this.timeout.isNegative() && !this.timeout.isZero());
        }
    }

    /**
     * Exponential backoff between attempts of one dependency check.
     */
    public static class Retry {

        /**
         * Pause after the first failed attempt.
         */
        @NotNull
        private Duration initialInterval = Duration.ofSeconds(1);

        /**
         * Factor the pause is multiplied by after every further failed attempt.
         */
        @Min(1)
        private double multiplier = 2.0;

        /**
         * Longest pause between attempts.
         */
        @NotNull
        private Duration maxInterval = Duration.ofSeconds(30);

        public Duration getInitialInterval() {
            return this.initialInterval;
        }

        public void setInitialInterval(Duration initialInterval) {
            this.initialInterval = initialInterval;
        }

        public double getMultiplier() {
            return this.multiplier;
        }

        public void setMultiplier(double multiplier) {
            this.multiplier = multiplier;
        }

        public Duration getMaxInterval() {
            return this.maxInterval;
        }

        public void setMaxInterval(Duration maxInterval) {
            this.maxInterval = maxInterval;
        }

        @AssertTrue(message = "initial-interval must be positive and max-interval must not be shorter than it")
        boolean isIntervalsConsistent() {
            if (this.initialInterval == null || this.maxInterval == null) {
                return true;
            }
            return !this.initialInterval.isNegative() && !this.initialInterval.isZero()
                    && this.maxInterval.compareTo(this.initialInterval) >= 0;
        }
    }
}
