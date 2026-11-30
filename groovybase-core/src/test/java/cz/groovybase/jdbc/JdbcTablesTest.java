package cz.groovybase.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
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

    @Test
    void textThatFitsTheBytesIsLeftAsItIs() {
        String twoBytesEach = "\u0159".repeat(2000);

        assertThat(JdbcTables.truncateUtf8(twoBytesEach, 4000)).isSameAs(twoBytesEach);
        assertThat(JdbcTables.truncateUtf8("", 4000)).isEmpty();
        assertThat(JdbcTables.truncateUtf8(null, 4000)).isNull();
    }

    @Test
    void textIsCutToTheGivenNumberOfUtf8Bytes() {
        String threeBytesEach = "\u20AC".repeat(2000);

        String cut = JdbcTables.truncateUtf8(threeBytesEach, 4000);

        assertThat(cut).isEqualTo("\u20AC".repeat(1332) + "...");
        assertThat(cut.getBytes(StandardCharsets.UTF_8)).hasSize(3999);
    }

    @Test
    void cutDoesNotSplitACharacterOfFourBytes() {
        String fourBytesEach = "\uD83D\uDE00".repeat(1001);

        String cut = JdbcTables.truncateUtf8("a" + fourBytesEach, 4000);

        assertThat(cut).isEqualTo("a" + "\uD83D\uDE00".repeat(999) + "...");
        assertThat(cut.getBytes(StandardCharsets.UTF_8)).hasSize(4000);
    }
}
