package cz.groovybase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import cz.groovybase.script.MigrationScript;

class GroovyScriptExecutorTest {

    private final GroovyScriptExecutor executor = new GroovyScriptExecutor();

    private static MigrationScript script(String fileName, String content) {
        return MigrationScript.of(fileName, "test:" + fileName, content);
    }

    @Test
    void supportsGroovyFilesOnly() {
        assertThat(this.executor.supports(script("V1__a.groovy", "1"))).isTrue();
        assertThat(this.executor.supports(script("V1__a.GROOVY", "1"))).isTrue();
        assertThat(this.executor.supports(script("V1__a.kts", "1"))).isFalse();
    }

    @Test
    void scriptSeesItsBindings() throws Exception {
        List<Object> sink = new ArrayList<>();
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("sink", sink);
        bindings.put("scriptName", "V1__a.groovy");

        this.executor.execute(script("V1__a.groovy", "sink << \"hello from ${scriptName}\"\nsink << (1..3).sum()"),
                bindings);

        assertThat(sink).hasSize(2);
        assertThat(sink.get(0).toString()).isEqualTo("hello from V1__a.groovy");
        assertThat(sink.get(1)).isEqualTo(6);
    }

    @Test
    void scriptCanUseClassesOfTheApplication() throws Exception {
        List<Object> sink = new ArrayList<>();

        this.executor.execute(script("V1__a.groovy", """
                import cz.groovybase.script.ScriptVersion

                sink << ScriptVersion.parse('001.2').canonical()
                """), Map.of("sink", sink));

        assertThat(sink).containsExactly("1.2");
    }

    @Test
    void exceptionThrownByTheScriptIsReportedAsIs() {
        Throwable thrown = catchThrowable(() -> this.executor.execute(script("V7__load-data.groovy", """
                def a = 1
                throw new IllegalStateException('role ADMIN is missing')
                """), Map.of()));

        assertThat(thrown).isExactlyInstanceOf(IllegalStateException.class).hasMessage("role ADMIN is missing");
        assertThat(thrown.getStackTrace())
                .anySatisfy(frame -> {
                    assertThat(frame.getFileName()).isEqualTo("V7__load_data.groovy");
                    assertThat(frame.getLineNumber()).isEqualTo(2);
                });
    }

    @Test
    void failedGroovyAssertIsPropagated() {
        assertThatThrownBy(() -> this.executor.execute(script("V1__a.groovy", "assert 1 == 2 : 'numbers differ'"),
                Map.of())).isInstanceOf(AssertionError.class).hasMessageContaining("numbers differ");
    }

    @Test
    void compilationErrorNamesTheScript() {
        assertThatThrownBy(() -> this.executor.execute(script("V3__broken.groovy", "def x = \n )"), Map.of()))
                .isInstanceOf(Exception.class).hasMessageContaining("V3__broken.groovy");
    }

    @Test
    void scriptWithDottedVersionAndDashesInTheNameRuns() throws Exception {
        List<Object> sink = new ArrayList<>();

        this.executor.execute(script("V1.2.3__init-roles.v2.groovy", "sink << 'ran'"), Map.of("sink", sink));
        this.executor.execute(script("R__refresh-cache.groovy", "sink << 'ran too'"), Map.of("sink", sink));

        assertThat(sink).containsExactly("ran", "ran too");
        assertThat(GroovyScriptExecutor.engineFileName(script("V1.2.3__init-roles.v2.groovy", "1")))
                .isEqualTo("V1_2_3__init_roles_v2.groovy");
    }

    @Test
    void scriptIdentifiedByItsPathRunsWhateverItsPathLooksLike() throws Exception {
        List<Object> sink = new ArrayList<>();

        this.executor.execute(MigrationScript.ofPath("1.0/001-init roles.groovy", "test:a", "sink << 'one'", false),
                Map.of("sink", sink));
        this.executor.execute(
                MigrationScript.ofPath("classpath:/shared/\u010di\u0161t\u011bn\u00ed.groovy", "test:b", "sink << 'two'", true),
                Map.of("sink", sink));
        this.executor.execute(MigrationScript.ofPath("../for.groovy", "test:c", "sink << 'three'", false),
                Map.of("sink", sink));

        assertThat(sink).containsExactly("one", "two", "three");
    }

    @Test
    void exceptionOfAScriptIdentifiedByItsPathPointsToItsLine() {
        Throwable thrown = catchThrowable(() -> this.executor.execute(MigrationScript.ofPath("1.0/001-init.groovy",
                "test:a", "def a = 1\nthrow new IllegalStateException('role ADMIN is missing')\n", false), Map.of()));

        assertThat(thrown).isExactlyInstanceOf(IllegalStateException.class).hasMessage("role ADMIN is missing");
        assertThat(thrown.getStackTrace()).anySatisfy(frame -> {
            assertThat(frame.getFileName()).isEqualTo(
                    GroovyScriptExecutor.engineFileName(MigrationScript.ofPath("1.0/001-init.groovy", "test:a", "1", false)));
            assertThat(frame.getLineNumber()).isEqualTo(2);
        });
    }

    @Test
    void scriptsDoNotShareVariables() throws Exception {
        this.executor.execute(script("V1__a.groovy", "leaked = 'from V1'"), new HashMap<>());

        assertThatThrownBy(() -> this.executor.execute(script("V2__b.groovy", "println leaked"), new HashMap<>()))
                .hasMessageContaining("leaked");
    }

    @Test
    void contextClassLoaderIsRestored() throws Exception {
        ClassLoader custom = new ClassLoader(getClass().getClassLoader()) {
        };
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        List<Object> sink = new ArrayList<>();

        new GroovyScriptExecutor(custom).execute(
                script("V1__a.groovy", "sink << Thread.currentThread().contextClassLoader"), Map.of("sink", sink));

        assertThat(sink).containsExactly(custom);
        assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(before);
    }
}
