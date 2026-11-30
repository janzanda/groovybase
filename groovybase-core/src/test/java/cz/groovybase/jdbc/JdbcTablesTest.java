package cz.groovybase.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class JdbcTablesTest {

    @Test
    void inMemoryUrlsAreRecognised() {
        List<String> urls = List.of("jdbc:h2:mem:demo", "jdbc:h2:mem:", "jdbc:hsqldb:mem:demo", "jdbc:hsqldb:mem:.",
                "jdbc:hsqldb:MEM:upper", "jdbc:hsqldb:mem:withprops;shutdown=true", "jdbc:derby:memory:demo",
                "jdbc:sqlite::memory:", "jdbc:sqlite:", "jdbc:sqlite::memory:?foreign_keys=on",
                "jdbc:sqlite:?foreign_keys=on", "jdbc:sqlite:file::memory:", "jdbc:sqlite:file::memory:?cache=shared",
                "jdbc:sqlite:file:memdb1?mode=memory&cache=shared", "jdbc:sqlite:file:x?cache=shared&mode=memory");

        for (String url : urls) {
            assertThat(JdbcTables.isInMemoryUrl(url)).as(url).isTrue();
        }
    }

    @Test
    void otherUrlsAreNotTakenForInMemory() {
        List<String> urls = List.of("jdbc:h2:file:./work/h2file", "jdbc:h2:./work/h2plain", "jdbc:h2:./work/mem:odd",
                "jdbc:h2:MEM:upper", "jdbc:hsqldb:file:./work/hsqlfile", "jdbc:hsqldb:./work/hsqlplain",
                "jdbc:derby:./work/derbyfile", "jdbc:derby:directory:./work/derbydir",
                "jdbc:sqlite:./work/sqlitefile.db", "jdbc:sqlite:file:./work/sqliteuri.db", "jdbc:sqlite::MEMORY:",
                "jdbc:sqlite:./work/mode=memory.db", "jdbc:sqlite:./work/:memory:",
                "jdbc:sqlite:file:./work/uri.db?mode=rwc", "jdbc:sqlite:file:./work/real.db?cache=shared",
                "jdbc:postgresql://localhost:5432/app", "jdbc:mysql://localhost:3306/mem", "");

        for (String url : urls) {
            assertThat(JdbcTables.isInMemoryUrl(url)).as(url).isFalse();
        }
        assertThat(JdbcTables.isInMemoryUrl(null)).isFalse();
    }
}
