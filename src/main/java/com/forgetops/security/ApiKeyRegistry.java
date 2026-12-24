package com.forgetops.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The API keys the server accepts, from configuration: "name:ROLE+ROLE:sha256-of-the-key", comma-separated.
 *
 * Only the SHA-256 of each key is ever configured or kept, so the config, a heap dump or a log can't leak a
 * usable key. Keys are random 256-bit values (openssl rand -hex 32), so a plain SHA-256 is enough: there is
 * no dictionary to guess from, unlike passwords. Lookup compares against EVERY configured hash with a
 * constant-time comparison, so response timing says nothing about how close a guess was.
 */
public final class ApiKeyRegistry {

    static final int MIN_KEY_LENGTH = 32;
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9.-]{1,62}");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    private record Entry(Caller caller, byte[] hash) {
    }

    private final List<Entry> entries;

    private ApiKeyRegistry(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    /** Parses and validates; a malformed entry stops the app (a typo must not silently lock out or let in). */
    public static ApiKeyRegistry parse(String config) {
        List<Entry> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<String> hashes = new HashSet<>();
        if (config == null || config.isBlank()) {
            return new ApiKeyRegistry(entries);
        }
        int n = 0;
        for (String raw : config.split(",")) {
            n++;
            String item = raw.trim();
            if (item.isEmpty()) {
                continue;
            }
            String[] parts = item.split(":");
            if (parts.length != 3) {
                throw new IllegalStateException("API key entry #" + n + " must look like name:ROLE+ROLE:sha256");
            }
            String name = parts[0].trim().toLowerCase(Locale.ROOT);
            if (!NAME.matcher(name).matches()) {
                throw new IllegalStateException("API key entry #" + n + ": bad caller name");
            }
            EnumSet<Role> roles = EnumSet.noneOf(Role.class);
            for (String role : parts[1].split("\\+")) {
                try {
                    roles.add(Role.valueOf(role.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("API key entry #" + n + " (" + name + "): unknown role '" + role + "'");
                }
            }
            String hash = parts[2].trim().toLowerCase(Locale.ROOT);
            if (!SHA256_HEX.matcher(hash).matches()) {
                throw new IllegalStateException("API key entry #" + n + " (" + name + "): the key must be given as its "
                        + "SHA-256 in hex (64 characters), never the key itself");
            }
            if (!names.add(name)) {
                throw new IllegalStateException("Two API key entries for caller " + name);
            }
            if (!hashes.add(hash)) {
                throw new IllegalStateException("Two callers share one API key (" + name + ")");
            }
            entries.add(new Entry(new Caller(name, Set.copyOf(roles)), HexFormat.of().parseHex(hash)));
        }
        return new ApiKeyRegistry(entries);
    }

    /** The caller this key belongs to, if any. Every entry is compared, in constant time. */
    public Optional<Caller> lookup(String presentedKey) {
        if (presentedKey == null || presentedKey.length() < MIN_KEY_LENGTH || presentedKey.length() > 512) {
            return Optional.empty();
        }
        byte[] presented = sha256(presentedKey);
        Caller found = null;
        for (Entry e : entries) {
            if (MessageDigest.isEqual(e.hash(), presented) && found == null) {
                found = e.caller();
            }
        }
        return Optional.ofNullable(found);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    public static byte[] sha256(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(String key) {
        return HexFormat.of().formatHex(sha256(key));
    }
}
