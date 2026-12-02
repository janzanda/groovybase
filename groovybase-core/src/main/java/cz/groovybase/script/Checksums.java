package cz.groovybase.script;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import cz.groovybase.Internal;

/**
 * SHA-256 checksum of normalized script content.
 *
 * <p>Normalization makes the checksum independent of how the file was checked out or saved:
 * a leading byte order mark is dropped, {@code CRLF} and {@code CR} line endings become {@code LF}
 * and trailing whitespace at the very end of the file is ignored. Nothing else is touched, so any
 * change to the code itself (including whitespace inside it) changes the checksum.
 */
@Internal
public final class Checksums {

    private Checksums() {
    }

    /** Returns the normalized content the checksum is computed from. */
    public static String normalize(String content) {
        String text = content;
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
    }

    /** Returns the lower-case hex SHA-256 of the normalized content (64 characters). */
    public static String sha256(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(normalize(content).getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}
