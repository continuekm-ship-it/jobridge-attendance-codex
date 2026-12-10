package jp.jobridge.attendance.config.migration;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;
import org.flywaydb.core.api.ResourceProvider;
import org.flywaydb.core.api.resource.LoadableResource;

final class VerifiedMigrationResourceProvider implements ResourceProvider {
    private static final int MAX_RESOURCE_BYTES = 1024 * 1024;
    private static final String DIRECTORY = "db/migration/";
    private static final String BOOT_LOADER = "org.springframework.boot.loader.launch.LaunchedClassLoader";
    private static final String BOOT_URL_PREFIX = "jar:nested:";
    private final Map<String, LoadableResource> resources;

    record Candidate(String filename, byte[] bytes) { }

    static VerifiedMigrationResourceProvider fromApplicationArtifact() {
        ClassLoader application = VerifiedMigrationResourceProvider.class.getClassLoader();
        var inventory = inspectClasspath(application, Thread.currentThread().getContextClassLoader());
        var anchor = VerifiedMigrationResourceProvider.class.getResource(
                "VerifiedMigrationResourceProvider.class");
        if (anchor == null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        try {
            if ("file".equals(anchor.getProtocol())) {
                Path root = localPath(anchor.toURI());
                for (String ignored : VerifiedMigrationResourceProvider.class.getName().split("\\.")) {
                    root = root.getParent();
                }
                return matchInventory(inventory, fromDirectory(root.resolve(DIRECTORY)));
            }
            String location = anchor.toExternalForm();
            if (location.startsWith(BOOT_URL_PREFIX)) {
                int separator = location.lastIndexOf("!/");
                var candidates = new ArrayList<Candidate>();
                scanBootRoot(location.substring(0, separator + 2), candidates);
                return matchInventory(inventory, new VerifiedMigrationResourceProvider(candidates));
            }
            if (location.startsWith("jar:file:/")) {
                if (anchor.openConnection() instanceof JarURLConnection jar) {
                    checkLocalPath(localPath(jar.getJarFileURL().toURI()));
                    jar.setUseCaches(false);
                    return matchInventory(inventory, fromJar(jar));
                }
            }
        } catch (IOException | java.net.URISyntaxException | RuntimeException failure) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_VERIFICATION_FAILED");
        }
        throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
    }

    private static VerifiedMigrationResourceProvider matchInventory(VerifiedMigrationResourceProvider inventory,
            VerifiedMigrationResourceProvider artifact) {
        // Both snapshots have passed the same exact name and byte allowlist.
        if (!inventory.resources.keySet().equals(artifact.resources.keySet())) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_SET_MISMATCH");
        }
        return artifact;
    }

    static VerifiedMigrationResourceProvider inspectClasspath(ClassLoader... loaders) {
        var visitedLoaders = new HashSet<ClassLoader>();
        var visitedRoots = new HashSet<Path>();
        var candidates = new ArrayList<Candidate>();
        try {
            for (ClassLoader loader : loaders) {
                for (ClassLoader current = loader; current != null && visitedLoaders.add(current);
                        current = current.getParent()) {
                    if (current == ClassLoader.getPlatformClassLoader()) {
                        continue;
                    }
                    if (current == ClassLoader.getSystemClassLoader()) {
                        String classpath = System.getProperty("java.class.path");
                        if (classpath == null || classpath.isBlank()) {
                            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
                        }
                        for (String root : classpath.split(java.util.regex.Pattern.quote(File.pathSeparator), -1)) {
                            // An empty classpath element denotes the working directory.
                            Path local = Path.of(root).toAbsolutePath().normalize();
                            if (local.toString().startsWith("\\\\")) {
                                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
                            }
                            scanRoot(local.toUri(), visitedRoots, candidates);
                        }
                    } else if (current instanceof URLClassLoader urls
                            && (current.getClass() == URLClassLoader.class
                                || BOOT_LOADER.equals(current.getClass().getName()))) {
                        for (URL root : urls.getURLs()) {
                            if (BOOT_LOADER.equals(current.getClass().getName())
                                    && root.toExternalForm().startsWith(BOOT_URL_PREFIX)) {
                                scanBootRoot(root.toExternalForm(), candidates);
                            } else {
                                scanRoot(root.toURI(), visitedRoots, candidates);
                            }
                        }
                    } else {
                        throw MigrationSafetyValidator.rejected("MIGRATION_CLASS_LOADER_UNSUPPORTED");
                    }
                }
            }
            return new VerifiedMigrationResourceProvider(candidates);
        } catch (IOException | java.net.URISyntaxException | IllegalArgumentException | SecurityException failure) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_VERIFICATION_FAILED");
        }
    }

    private static void scanRoot(URI uri, Set<Path> visited, List<Candidate> candidates)
            throws IOException, java.net.URISyntaxException {
        Path path = localPath(uri);
        checkLocalPath(path);
        if (!visited.add(path)) {
            return;
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            Path folder = path.resolve(DIRECTORY);
            checkLocalPath(folder);
            if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                readDirectory(folder, candidates);
            } else if (!Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
            }
        } else {
            try (var jar = new JarFile(path.toFile())) {
                readJar(jar, DIRECTORY, candidates);
                var manifest = jar.getManifest();
                String classpath = manifest == null ? null
                        : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                if (classpath != null && !classpath.isBlank()) {
                    for (String item : classpath.trim().split("\\s+")) {
                        scanRoot(uri.resolve(new URI(item)), visited, candidates);
                    }
                }
            }
        }
    }

    private static Path localPath(URI uri) {
        if (!"file".equals(uri.getScheme()) || uri.getRawAuthority() != null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        Path path = Path.of(uri).toAbsolutePath().normalize();
        if (path.toString().startsWith("\\\\")) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        return path;
    }

    private static void scanBootRoot(String root, List<Candidate> candidates)
            throws IOException, java.net.URISyntaxException {
        int separator = root.indexOf("/!", BOOT_URL_PREFIX.length());
        if (separator < 0 || !root.endsWith("!/")) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        Path container = localPath(new URI("file:" + root.substring(BOOT_URL_PREFIX.length(), separator)));
        checkLocalPath(container);
        String entryName = root.substring(separator + 2, root.length() - 2);
        try (var outer = new JarFile(container.toFile())) {
            if ("BOOT-INF/classes/".equals(entryName)) {
                readJar(outer, entryName + DIRECTORY, candidates);
                return;
            }
            if (!entryName.matches("BOOT-INF/lib/[A-Za-z0-9_.+-]+[.]jar")) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
            }
            var archive = outer.getJarEntry(entryName);
            if (archive == null || archive.isDirectory()) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
            }
            try (var nested = new ZipInputStream(outer.getInputStream(archive))) {
                for (var entry = nested.getNextEntry(); entry != null; entry = nested.getNextEntry()) {
                    String name = entry.getName();
                    if ("META-INF/MANIFEST.MF".equalsIgnoreCase(name)) {
                        var manifest = new java.util.jar.Manifest(new ByteArrayInputStream(readResource(nested)));
                        if (manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) != null) {
                            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
                        }
                    }
                    String filename = migrationFilename(name, entry.isDirectory(), DIRECTORY);
                    if (filename != null) {
                        candidates.add(new Candidate(filename, readResource(nested)));
                    }
                }
            }
        }
    }

    private static void checkLocalPath(Path path) throws IOException {
        for (Path parent = path; parent != null; parent = parent.getParent()) {
            if (Files.isSymbolicLink(parent)
                    || (Files.exists(parent, LinkOption.NOFOLLOW_LINKS)
                        && !parent.toRealPath().equals(parent))) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
            }
        }
    }

    private static VerifiedMigrationResourceProvider fromDirectory(Path directory) throws IOException {
        checkLocalPath(directory);
        var candidates = new ArrayList<Candidate>();
        readDirectory(directory, candidates);
        return new VerifiedMigrationResourceProvider(candidates);
    }

    private static void readDirectory(Path directory, List<Candidate> candidates) throws IOException {
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                checkLocalPath(entry);
                String filename = entry.getFileName().toString();
                if (!MigrationSafetyValidator.expectedNames().contains(filename)
                        || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_SET_MISMATCH");
                }
                try (var input = Files.newInputStream(entry, LinkOption.NOFOLLOW_LINKS)) {
                    candidates.add(new Candidate(filename, readResource(input)));
                }
            }
        }
    }

    private static VerifiedMigrationResourceProvider fromJar(JarURLConnection connection) throws IOException {
        String classEntry = connection.getEntryName();
        String classPath = VerifiedMigrationResourceProvider.class.getName().replace('.', '/') + ".class";
        if (classEntry == null || !classEntry.endsWith(classPath)) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        String prefix = classEntry.substring(0, classEntry.length() - classPath.length()) + DIRECTORY;
        var candidates = new ArrayList<Candidate>();
        try (var archive = connection.getJarFile()) {
            readJar(archive, prefix, candidates);
        }
        return new VerifiedMigrationResourceProvider(candidates);
    }

    private static void readJar(JarFile archive, String prefix, List<Candidate> candidates) throws IOException {
        var entries = archive.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String name = entry.getName();
            String filename = migrationFilename(name, entry.isDirectory(), prefix);
            if (filename == null) {
                continue;
            }
            try (var input = archive.getInputStream(entry)) {
                candidates.add(new Candidate(filename, readResource(input)));
            }
        }
    }

    static byte[] readResource(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_RESOURCE_BYTES + 1);
        if (bytes.length > MAX_RESOURCE_BYTES) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_SIZE_EXCEEDED");
        }
        return bytes;
    }

    private static String migrationFilename(String name, boolean directory, String prefix) {
        if (name.startsWith("META-INF/versions/") && name.contains("/" + DIRECTORY)) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_ORIGIN_INVALID");
        }
        if (!name.startsWith(prefix) || (directory && prefix.equals(name))) {
            return null;
        }
        String filename = name.substring(prefix.length());
        if (directory || !MigrationSafetyValidator.expectedNames().contains(filename)) {
            throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_SET_MISMATCH");
        }
        return filename;
    }

    VerifiedMigrationResourceProvider(Collection<Candidate> candidates) {
        Map<String, byte[]> raw = new HashMap<>();
        for (Candidate candidate : candidates) {
            if (!MigrationSafetyValidator.expectedNames().contains(candidate.filename())
                    || candidate.bytes() == null || raw.containsKey(candidate.filename())) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_SET_MISMATCH");
            }
            raw.put(candidate.filename(), candidate.bytes().clone());
        }
        var verified = MigrationSafetyValidator.verify(raw);
        Map<String, LoadableResource> snapshot = new HashMap<>();
        for (String filename : verified.names()) {
            snapshot.put(filename, new Snapshot(filename, verified.text(filename)));
        }
        resources = Map.copyOf(snapshot);
    }

    @Override
    public LoadableResource getResource(String name) {
        if (name == null) { return null; }
        String filename = name.startsWith(DIRECTORY) ? name.substring(DIRECTORY.length()) : name;
        return resources.get(filename);
    }

    @Override
    public Collection<LoadableResource> getResources(String prefix, String[] suffixes) {
        return resources.values().stream()
                .filter(resource -> resource.getFilename().startsWith(prefix))
                .filter(resource -> Arrays.stream(suffixes).anyMatch(resource.getFilename()::endsWith))
                .sorted()
                .toList();
    }

    private static final class Snapshot extends LoadableResource {
        private final String filename;
        private final String sql;

        private Snapshot(String filename, String sql) {
            this.filename = filename;
            this.sql = sql;
        }

        @Override public Reader read() { return new StringReader(sql); }
        @Override public String getFilename() { return filename; }
        @Override public String getAbsolutePath() { return DIRECTORY + filename; }
        @Override public String getAbsolutePathOnDisk() { return getAbsolutePath(); }
        @Override public String getRelativePath() { return getAbsolutePath(); }
    }
}
