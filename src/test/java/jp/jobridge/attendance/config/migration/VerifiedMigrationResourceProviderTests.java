package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifiedMigrationResourceProviderTests {
    @TempDir
    Path temporary;

    @Test
    void inventoriesTheApplicationArtifact() {
        var provider = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        assertEquals(5, provider.getResources("V", new String[]{".sql"}).size());
    }

    @Test
    void findsIdenticalDuplicatesInJarWithoutDirectoryEntriesAcrossParentAndChild() throws Exception {
        var approved = candidates();
        Path original = temporary.resolve("original.jar");
        Path duplicate = temporary.resolve("duplicate.jar");
        writeJar(original, approved);
        writeJar(duplicate, java.util.List.of(approved.getFirst()));
        try (var parent = new URLClassLoader(new URL[]{original.toUri().toURL()}, null);
                var child = new URLClassLoader(new URL[]{duplicate.toUri().toURL()}, parent)) {
            assertEquals(5, VerifiedMigrationResourceProvider.inspectClasspath(parent)
                    .getResources("V", new String[]{".sql"}).size());
            assertThrows(IllegalStateException.class,
                    () -> VerifiedMigrationResourceProvider.inspectClasspath(child));
        }
    }

    @Test
    void rejectsUnknownLoaderAndExternalUrlWithoutOpeningIt() throws Exception {
        var unknown = new ClassLoader(null) { };
        assertEquals("MIGRATION_CLASS_LOADER_UNSUPPORTED", assertThrows(IllegalStateException.class,
                () -> VerifiedMigrationResourceProvider.inspectClasspath(unknown)).getMessage());
        URL remote = URI.create("https://example.invalid/fixture.jar").toURL();
        try (var external = new URLClassLoader(new URL[]{remote}, null)) {
            assertEquals("MIGRATION_RESOURCE_ORIGIN_INVALID", assertThrows(IllegalStateException.class,
                    () -> VerifiedMigrationResourceProvider.inspectClasspath(external)).getMessage());
        }
    }

    private static void writeJar(Path path, java.util.List<VerifiedMigrationResourceProvider.Candidate> entries)
            throws IOException {
        try (var jar = new JarOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries) {
                jar.putNextEntry(new JarEntry("db/migration/" + entry.filename()));
                jar.write(entry.bytes());
                jar.closeEntry();
            }
        }
    }

    @Test
    void exposesExactlyFiveImmutableSnapshots() throws IOException {
        var candidates = candidates();
        var provider = new VerifiedMigrationResourceProvider(candidates);
        var first = candidates.getFirst();
        var expected = new String(first.bytes(), StandardCharsets.UTF_8);
        first.bytes()[0] ^= 1;
        candidates.clear();
        assertEquals(5, provider.getResources("V", new String[]{".sql"}).size());
        assertTrue(provider.getResources("before", new String[]{".sql"}).isEmpty());
        assertNull(provider.getResource("file:/tmp/" + first.filename()));
        var resource = provider.getResource("db/migration/" + first.filename());
        try (var reader = new BufferedReader(resource.read())) {
            char[] content = new char[expected.length()];
            int offset = 0;
            while (offset < content.length) {
                int count = reader.read(content, offset, content.length - offset);
                assertTrue(count > 0, "Snapshot ended before the expected SQL length");
                offset += count;
            }
            assertEquals(expected, new String(content));
            assertEquals(-1, reader.read());
        }
    }

    @Test
    void rejectsIdenticalDuplicatesAndUnexpectedSqlCallbacksAndClasses() throws IOException {
        var original = candidates();
        var duplicate = new ArrayList<>(original);
        duplicate.add(original.getFirst());
        assertThrows(IllegalStateException.class, () -> new VerifiedMigrationResourceProvider(duplicate));
        for (String name : new String[]{"V006__extra.sql", "beforeMigrate.sql", "V006__Extra.class"}) {
            var added = new ArrayList<>(original);
            added.add(new VerifiedMigrationResourceProvider.Candidate(name, new byte[]{0}));
            assertThrows(IllegalStateException.class, () -> new VerifiedMigrationResourceProvider(added));
        }
    }

    @Test
    void rejectsMissingAndChangedBytes() throws IOException {
        var missing = candidates();
        missing.removeFirst();
        assertThrows(IllegalStateException.class, () -> new VerifiedMigrationResourceProvider(missing));
        var changed = candidates();
        changed.getFirst().bytes()[0] ^= 1;
        assertThrows(IllegalStateException.class, () -> new VerifiedMigrationResourceProvider(changed));
    }

    @Test
    void readsExactlyOneMiBButRejectsOneExtraByte() throws IOException {
        byte[] limit = new byte[1024 * 1024];
        limit[limit.length - 1] = 1;
        assertArrayEquals(limit, VerifiedMigrationResourceProvider.readResource(
                new java.io.ByteArrayInputStream(limit)));
        assertEquals("MIGRATION_RESOURCE_SIZE_EXCEEDED", assertThrows(IllegalStateException.class,
                () -> VerifiedMigrationResourceProvider.readResource(
                        new java.io.ByteArrayInputStream(new byte[limit.length + 1]))).getMessage());
    }

    @Test
    void rejectsUnapprovedSqlAtTheReadLimit() throws Exception {
        var entries = candidates();
        var original = entries.getFirst();
        byte[] modified = java.util.Arrays.copyOf(original.bytes(), 1024 * 1024);
        java.util.Arrays.fill(modified, original.bytes().length, modified.length, (byte) ' ');
        entries.set(0, new VerifiedMigrationResourceProvider.Candidate(original.filename(), modified));
        Path jar = temporary.resolve("unapproved.jar");
        writeJar(jar, entries);
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            assertThrows(IllegalStateException.class,
                    () -> VerifiedMigrationResourceProvider.inspectClasspath(loader));
        }
    }

    private static ArrayList<VerifiedMigrationResourceProvider.Candidate> candidates() throws IOException {
        var candidates = new ArrayList<VerifiedMigrationResourceProvider.Candidate>();
        for (String name : MigrationSafetyValidator.expectedNames()) {
            try (var input = VerifiedMigrationResourceProviderTests.class
                    .getResourceAsStream("/db/migration/" + name)) {
                assertNotNull(input);
                candidates.add(new VerifiedMigrationResourceProvider.Candidate(name, input.readAllBytes()));
            }
        }
        return candidates;
    }
}
