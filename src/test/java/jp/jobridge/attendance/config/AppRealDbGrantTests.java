package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** DB-free: the app account's grant draft equals exactly what the five slice catalogs need (no more, no less), and never grants DELETE/DDL. */
class AppRealDbGrantTests {
    private static Map<String, Set<String>> derived() {
        var out = new TreeMap<String, Set<String>>();
        var all = new ArrayList<String>();
        for (var t : List.of(UserJdbcSql.templates(), ScheduleJdbcSql.templates(), AttendanceJdbcSql.templates(), ReadModelJdbcSql.templates(), OperationsJdbcSql.templates())) all.addAll(t.keySet());
        var from = Pattern.compile("(?i)\\b(?:FROM|JOIN) ([a-z_]+)");
        var target = Pattern.compile("(?i)(?:INSERT INTO|UPDATE|DELETE FROM) ([a-z_]+)");
        for (String sql : all) {
            String s = sql.replaceAll("\\s+", " "), up = s.toUpperCase();
            String verb = up.startsWith("SELECT") ? "SELECT" : up.startsWith("INSERT") ? "INSERT" : up.startsWith("UPDATE") ? "UPDATE" : "OTHER";
            if (verb.equals("SELECT")) { var m = from.matcher(s); while (m.find()) out.computeIfAbsent(m.group(1), k -> new TreeSet<>()).add("SELECT"); }
            else { var m = target.matcher(s); assertTrue(m.find(), sql); out.computeIfAbsent(m.group(1), k -> new TreeSet<>()).add(verb);
                var f = from.matcher(s); while (f.find()) out.computeIfAbsent(f.group(1), k -> new TreeSet<>()).add("SELECT"); }
        }
        return out;
    }
    @Test void grantDraftEqualsWhatTheCatalogsNeed() throws Exception {
        var granted = new TreeMap<String, Set<String>>();
        var line = Pattern.compile("GRANT ([A-Z, ]+) ON jobridge_attendance_app_it\\.([a-z_]+) TO 'jobridge_app_it_app'@'localhost';");
        for (String l : Files.readAllLines(Path.of("docs/real-db/app_it_app_grant_draft.sql"))) {
            if (l.startsWith("--") || l.isBlank()) continue;
            var m = line.matcher(l);
            assertTrue(m.matches(), l);
            assertNull(granted.put(m.group(2), new TreeSet<>(Arrays.asList(m.group(1).split(", ")))), l);
        }
        assertEquals(derived(), granted);
        granted.values().forEach(v -> assertTrue(Set.of("SELECT", "INSERT", "UPDATE").containsAll(v)));
    }
    @Test void rootDraftsTouchOnlyTheAppItSchemaAndAccounts() throws Exception {
        for (String f : List.of("app_it_root_setup_draft.sql", "app_it_root_drop_draft.sql")) {
            for (String l : Files.readAllLines(Path.of("docs/real-db/" + f))) {
                if (l.startsWith("--") || l.isBlank()) continue;
                assertTrue(l.contains("jobridge_attendance_app_it") || l.contains("jobridge_app_it_admin") || l.contains("jobridge_app_it_app"), l);
                assertFalse(l.contains("*.*") || l.toUpperCase().contains("ALL PRIVILEGES") || l.toUpperCase().contains("SUPER"), l);
            }
        }
    }
}
