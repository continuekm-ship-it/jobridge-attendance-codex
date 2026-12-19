package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** QR-IMPL23 DB-free: the local-integration app account's grant draft equals exactly what the union catalog needs; no DELETE, no DDL; root drafts touch only the new schema/accounts. */
class LocalIntegrationGrantTests {
    static Map<String, Set<String>> derived() {
        var out = new TreeMap<String, Set<String>>();
        var from = Pattern.compile("(?i)\\b(?:FROM|JOIN) ([a-z_.]+)");
        var target = Pattern.compile("(?i)(?:INSERT INTO|UPDATE|DELETE FROM) ([a-z_]+)");
        for (String sql : LocalIntegrationCatalog.templates().keySet()) {
            String s = sql.replaceAll("\\s+", " "), up = s.toUpperCase();
            String verb = up.startsWith("SELECT") ? "SELECT" : up.startsWith("INSERT") ? "INSERT" : up.startsWith("UPDATE") ? "UPDATE" : "OTHER";
            if (!verb.equals("SELECT")) { var m = target.matcher(s); assertTrue(m.find(), sql); out.computeIfAbsent(m.group(1), k -> new TreeSet<>()).add(verb); }
            var f = from.matcher(s);
            while (f.find()) if (!f.group(1).toLowerCase().startsWith("information_schema.")) out.computeIfAbsent(f.group(1), k -> new TreeSet<>()).add("SELECT");
        }
        return out;
    }
    private static final String SCHEMA = "jobridge_attendance_local_it";
    @Test void grantDraftEqualsWhatTheUnionCatalogNeeds() throws Exception {
        var granted = new TreeMap<String, Set<String>>();
        var line = Pattern.compile("GRANT ([A-Z, ]+) ON " + SCHEMA + "\\.([a-z_]+) TO 'jobridge_local_it_app'@'localhost';");
        for (String l : Files.readAllLines(Path.of("docs/real-db/local_it_app_grant_draft.sql"))) {
            if (l.startsWith("--") || l.isBlank()) continue;
            var m = line.matcher(l);
            assertTrue(m.matches(), l);
            assertNull(granted.put(m.group(2), new TreeSet<>(Arrays.asList(m.group(1).split(", ")))), l);
        }
        assertEquals(derived(), granted);
        granted.values().forEach(v -> assertTrue(Set.of("SELECT", "INSERT", "UPDATE").containsAll(v)));
    }
    @Test void rootDraftsTouchOnlyTheNewSchemaAndAccounts() throws Exception {
        for (String f : List.of("local_it_root_setup_draft.sql", "local_it_root_drop_draft.sql")) {
            for (String l : Files.readAllLines(Path.of("docs/real-db/" + f))) {
                if (l.startsWith("--") || l.isBlank()) continue;
                assertTrue(l.contains(SCHEMA) || l.contains("jobridge_local_it_admin") || l.contains("jobridge_local_it_app"), l);
                assertFalse(l.contains("*.*") || l.toUpperCase().contains("ALL PRIVILEGES") || l.toUpperCase().contains("SUPER"), l);
            }
        }
    }
    @Test void seedDraftOnlyInsertsTheNotificationSoundRow() throws Exception {
        for (String l : Files.readAllLines(Path.of("docs/real-db/local_it_seed_draft.sql"))) {
            if (l.startsWith("--") || l.isBlank()) continue;
            assertTrue(l.startsWith("INSERT INTO settings") && l.contains("NOTIFICATION_SOUND"), l);
        }
    }
    @Test void launchersOpenOnlyATemporaryCopyAndKeepTheSourceGateClosed() throws Exception {
        for (String f : List.of("run-local-it-provision.ps1", "run-local-it-entry.ps1")) {
            String text = Files.readString(Path.of("docs/real-db/" + f));
            assertTrue(text.contains("$env:TEMP") && text.contains("return true; }") && text.contains("GATE_LINE_NOT_FOUND"), f);
            assertFalse(text.toLowerCase().contains("password ="), f);
            if (f.contains("entry")) assertTrue(text.contains("-Dmariadb.logging.disable=true"), f);
        }
    }
}
