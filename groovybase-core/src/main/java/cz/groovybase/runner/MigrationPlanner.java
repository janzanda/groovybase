package cz.groovybase.runner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.runner.PlannedScript.Reason;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptOrder;
import cz.groovybase.script.ScriptType;
import cz.groovybase.script.ScriptVersion;

/**
 * Decides which scripts to execute by comparing the scripts of the application with the changelog.
 *
 * <ul>
 * <li>a script without a changelog entry is executed,</li>
 * <li>a script whose last execution failed is executed again (whether or not it changed),</li>
 * <li>a successfully executed versioned script is never executed again; if its checksum changed,
 * that is an error or a warning depending on the policy,</li>
 * <li>a successfully executed repeatable script is executed again when its checksum changed.</li>
 * </ul>
 */
public final class MigrationPlanner {

    private MigrationPlanner() {
    }

    /**
     * Plans scripts that are ordered by version.
     *
     * @param scripts   scripts in execution order
     * @param changelog changelog entries keyed by script identity
     * @param policy    handling of changed versioned scripts
     * @throws ChecksumMismatchException if a versioned script changed and the policy is {@code FAIL}
     */
    public static MigrationPlan plan(List<MigrationScript> scripts, Map<String, ChangelogEntry> changelog,
            ChecksumMismatchPolicy policy) {
        return plan(scripts, ScriptOrder.BY_VERSION, changelog, policy);
    }

    /**
     * @param scripts   scripts in execution order
     * @param order     what that order is based on; it decides what counts as a script executed out of order
     * @param changelog changelog entries keyed by script identity
     * @param policy    handling of changed versioned scripts
     * @throws ChecksumMismatchException if a versioned script changed and the policy is {@code FAIL}
     */
    public static MigrationPlan plan(List<MigrationScript> scripts, ScriptOrder order,
            Map<String, ChangelogEntry> changelog, ChecksumMismatchPolicy policy) {
        List<PlannedScript> toRun = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        Set<String> known = new HashSet<>();
        int upToDate = 0;
        HighestVersion highest = order == ScriptOrder.BY_VERSION ? highestSuccessfulVersion(changelog) : null;
        Map<String, String> executedLater = order == ScriptOrder.AS_LISTED ? executedLater(scripts, changelog)
                : Map.of();

        for (MigrationScript script : scripts) {
            known.add(script.id());
            ChangelogEntry entry = changelog.get(script.id());
            if (entry == null) {
                if (script.type() == ScriptType.VERSIONED && highest != null
                        && script.version().compareTo(highest.version()) < 0) {
                    warnings.add("Script " + script.fileName() + " has a lower version than the already executed "
                            + highest.fileName() + "; it is executed out of order");
                }
                if (executedLater.containsKey(script.id())) {
                    warnings.add("Script " + script.fileName() + " is listed before the already executed "
                            + executedLater.get(script.id()) + "; it is executed out of order");
                }
                toRun.add(new PlannedScript(script, Reason.NEW));
            }
            else if (entry.status() == ExecutionStatus.FAILED) {
                toRun.add(new PlannedScript(script, Reason.RETRY_AFTER_FAILURE));
            }
            else if (entry.checksum().equals(script.checksum())) {
                upToDate++;
            }
            else if (script.type() == ScriptType.REPEATABLE) {
                toRun.add(new PlannedScript(script, Reason.CHANGED));
            }
            else {
                mismatches.add(script.fileName() + " (executed " + entry.executedAt() + " as " + entry.fileName()
                        + " with checksum " + entry.checksum() + ", now " + script.checksum() + ")");
            }
        }

        if (!mismatches.isEmpty()) {
            if (policy == ChecksumMismatchPolicy.FAIL) {
                throw new ChecksumMismatchException("Already executed script" + (mismatches.size() == 1 ? " was" : "s were")
                        + " modified: " + String.join("; ", mismatches) + ". Executed versioned scripts must not"
                        + " change; put the change into a new script, or set groovybase.checksum-mismatch=warn"
                        + " to tolerate it.");
            }
            for (String mismatch : mismatches) {
                warnings.add("Already executed script was modified and is NOT executed again: " + mismatch);
            }
            upToDate += mismatches.size();
        }

        List<String> orphaned = changelog.keySet().stream().filter(id -> !known.contains(id)).sorted().toList();
        return new MigrationPlan(List.copyOf(toRun), upToDate, List.copyOf(warnings), orphaned);
    }

    /**
     * For every script that is listed before a successfully executed one: the file name of the nearest
     * such script after it.
     */
    private static Map<String, String> executedLater(List<MigrationScript> scripts,
            Map<String, ChangelogEntry> changelog) {
        Map<String, String> result = new HashMap<>();
        String nearest = null;
        for (int i = scripts.size() - 1; i >= 0; i--) {
            MigrationScript script = scripts.get(i);
            if (nearest != null) {
                result.put(script.id(), nearest);
            }
            ChangelogEntry entry = changelog.get(script.id());
            if (entry != null && entry.status() == ExecutionStatus.SUCCESS) {
                nearest = script.fileName();
            }
        }
        return result;
    }

    private static HighestVersion highestSuccessfulVersion(Map<String, ChangelogEntry> changelog) {
        HighestVersion highest = null;
        for (ChangelogEntry entry : changelog.values()) {
            if (entry.type() != ScriptType.VERSIONED || entry.status() != ExecutionStatus.SUCCESS
                    || entry.version() == null) {
                continue;
            }
            ScriptVersion version;
            try {
                version = ScriptVersion.parse(entry.version());
            }
            catch (IllegalArgumentException ex) {
                continue;
            }
            if (highest == null || version.compareTo(highest.version()) > 0) {
                highest = new HighestVersion(version, entry.fileName());
            }
        }
        return highest;
    }

    private record HighestVersion(ScriptVersion version, String fileName) {
    }
}
