package cz.groovybase.script;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChecksumsTest {

    private static final String UNIX = "def a = 1\nprintln a\n";

    @Test
    void isSha256Hex() {
        // echo -n "abc" | shasum -a 256
        assertThat(Checksums.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void lineEndingsDoNotChangeTheChecksum() {
        String windows = "def a = 1\r\nprintln a\r\n";
        String oldMac = "def a = 1\rprintln a\r";
        String mixed = "def a = 1\r\nprintln a\n";

        assertThat(Checksums.sha256(windows)).isEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256(oldMac)).isEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256(mixed)).isEqualTo(Checksums.sha256(UNIX));
    }

    @Test
    void byteOrderMarkDoesNotChangeTheChecksum() {
        assertThat(Checksums.sha256("﻿" + UNIX)).isEqualTo(Checksums.sha256(UNIX));
    }

    @Test
    void trailingBlankLinesDoNotChangeTheChecksum() {
        assertThat(Checksums.sha256("def a = 1\nprintln a")).isEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256(UNIX + "\n\n  \n")).isEqualTo(Checksums.sha256(UNIX));
    }

    @Test
    void anyChangeInTheCodeChangesTheChecksum() {
        assertThat(Checksums.sha256("def a = 2\nprintln a\n")).isNotEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256("def a = 1\n\nprintln a\n")).isNotEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256("def a = 1 \nprintln a\n")).isNotEqualTo(Checksums.sha256(UNIX));
        assertThat(Checksums.sha256(" def a = 1\nprintln a\n")).isNotEqualTo(Checksums.sha256(UNIX));
    }

    @Test
    void nonAsciiContentIsHashedAsUtf8() {
        assertThat(Checksums.sha256("žluťoučký")).hasSize(64).isEqualTo(Checksums.sha256("žluťoučký\r\n"));
        assertThat(Checksums.sha256("žluťoučký")).isNotEqualTo(Checksums.sha256("zlutoucky"));
    }
}
