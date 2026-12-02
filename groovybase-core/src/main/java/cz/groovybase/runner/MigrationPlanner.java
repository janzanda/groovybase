package cz.groovybase.runner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import cz.groovybase.Internal;
import cz.groovybase.changelog.ChangelogEntry;
import cz.groovybase.changelog.ExecutionStatus;
import cz.groovybase.runner.PlannedScript.Reason;
import cz.groovybase.script.MigrationScript;
import cz.groovybase.script.ScriptType;

/**
 * Decides which scripts to execute by comparing the scripts of the application with the changelog.
 *
 * <ul>
 * <li>a script without a changelog entry is executed,</li>
 * <li>a script whose last execution failed is executed again (whether or not it changed),</li>
 * <li>a successfully executed script is never executed again; if its checksum changed, that is an
 * error or a warning depending on the policy,</li>
 * <li>unless it is repeatable: then it is executed again when its checksum changed,</li>
 * <li>or unless the checksum it was executed with is one of its
 * {@linkplain MigrationScript#validChecksums() valid checksums}: then it is up to date.</li>
 * </ul>
 */
@Internal
public final class MigrationPlanner {

    private MigrationPlanner() {
    }

    /**
     * @param scripts   scripts in execution order
     * @param changelog changelog entries keyed by script identity
     * @param policy    handling of a changed script that is executed once
     * @throws ChecksumMismatchException if such a script changed and the policy is {@code FAIL}
     */
    public static MigrationPlan plan(List<MigrationScript> scripts, Map<String, ChangelogEntry> changelog,
            ChecksumMismatchPolicy policy) {
        List<PlannedScript> toRun = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        Set<String> known = new HashSet<>();
        int upToDate = 0;
        Map<String, String> executedLater = executedLater(scripts, changelog);

        for (MigrationScript script : scripts) {
            known.add(script.id());
            ChangelogEntry entry = changelog.get(script.id());
            if (entry == null) {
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
            else if (script.validChecksums().contains(entry.checksum())) {
                upToDate++;
            }
            else {
                mismatches.add(script.fileName() + " (executed " + entry.executedAt() + " as " + entry.fileName()
                        + " with checksum " + entry.checksum() + ", now " + script.checksum() + ")");
            }
        }

        if (!mismatches.isEmpty()) {
            if (policy == ChecksumMismatchPolicy.FAIL) {
                throw new ChecksumMismatchException("Already executed script" + (mismatches.size() == 1 ? " was" : "s were")
                        + " modified: " + String.join("; ", mismatches) + ". A script that has been executed must"
                        + " not change, unless the master file gives it runOnChange=\"true\"; put the change into a"
                        + " new script. If the script had to be repaired and is not to be executed again where it"
                        + " has been executed, give it validChecksum=\"<the checksum it was executed with>\" in the"
                        + " master file. groovybase.checksum-mismatch=warn tolerates every modified script.");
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
}
