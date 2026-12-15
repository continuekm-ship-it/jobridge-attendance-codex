package jp.jobridge.attendance.config.migration;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.internal.resolver.ChecksumCalculator;
import jp.jobridge.attendance.config.DatabaseEnvironment;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Fixed C05 schema comparison. Reading a snapshot neither configures nor runs Flyway. */
final class C05MigrationVerification {
    private static final String RESOURCE = "/c05-verification/expected-schema.json";
    private static final String SHA = "3b5e8018c161a269c06d8e5f4eb15ea480153cdff5faff8d06847a0e28fd93c2";
    private static final int RESOURCE_SIZE = 74_007;
    private static final String SCHEMA = "jobridge_attendance_test";
    private static final String HISTORY = "flyway_schema_history";
    private static final String PRINCIPAL = "jobridge_test_migrator";
    private static final String COLLATION = "utf8mb4_general_ci";
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern COLUMN_TYPE = Pattern.compile(
            "(bigint|int|tinyint|varchar|char|date|time|timestamp|longtext|text)(?:\\((\\d+)\\))?( unsigned)?");
    private static final Pattern DECLARATION = Pattern.compile(
            "([A-Z]+)(?:\\((\\d+)\\))?(?: CHARACTER SET (ascii) COLLATE (ascii_bin))? "
            + "(NOT NULL|NULL|GENERATED ALWAYS AS \\((.+)\\) PERSISTENT)(?: DEFAULT (NULL|[01]))?( AUTO_INCREMENT)?");
    private static final Pattern NAMED_DEFINITION = Pattern.compile(
            "(?:CONSTRAINT |KEY )`([a-z][a-z0-9_]*)` (.*)");
    private static final Pattern FOREIGN_KEY = Pattern.compile(
            "FOREIGN KEY \\(([^)]+)\\) REFERENCES `([a-z][a-z0-9_]*)` \\(([^)]+)\\) ON DELETE (RESTRICT) ON UPDATE (RESTRICT)");
    private static final Pattern EXPRESSION_TOKEN = Pattern.compile(
            "\\s+|'(?:''|[^'\\\\])*'|`[a-zA-Z_][a-zA-Z0-9_]*`|[a-zA-Z0-9_]+|>=|<=|<>|!=|[(),=<>]");

    static final class Rejected extends IllegalStateException {
        private Rejected(String reason) { super("C05_" + reason); }
    }

    record Table(String name, String type, String engine, String collation, String charset) { }
    record Column(String table, String name, int ordinal, String type, Integer length, Integer precision,
            Integer scale, Integer timePrecision, boolean unsigned, boolean nullable, String defaultValue,
            String extra, String charset, String collation, String expression) { }
    record Constraint(String table, String name, String kind, List<String> columns, String refSchema,
            String refTable, List<String> refColumns, String deleteRule, String updateRule, String expression) {
        Constraint {
            columns = List.copyOf(columns);
            refColumns = List.copyOf(refColumns);
        }
    }
    record IndexPart(int ordinal, String column, String direction, Integer prefix, String packed) { }
    record Index(String table, String name, boolean unique, String type, String comment, String indexComment,
            String ignored, List<IndexPart> parts) {
        Index { parts = List.copyOf(parts); }
    }
    record History(int rank, String version, String description, String type, String script, Integer checksum,
            String installedBy, String installedOn, Integer executionTime, boolean success) { }
    record Migration(String script, String historyScript, String sha, int tables, int columns, int checksum) { }
    record Snapshot(List<Table> tables, List<Column> columns, List<Constraint> constraints, List<Index> indexes,
            Map<String, Long> rowCounts, List<History> history) {
        Snapshot {
            tables = List.copyOf(tables);
            columns = List.copyOf(columns);
            constraints = List.copyOf(constraints);
            indexes = List.copyOf(indexes);
            rowCounts = Map.copyOf(rowCounts);
            history = List.copyOf(history);
        }
    }
    private record Key(String table, String name) { }

    private final Map<String, Table> tables;
    private final Map<Key, Column> columns;
    private final Map<Key, Constraint> constraints;
    private final Map<Key, Index> indexes;
    private final Map<String, Set<String>> identifiers;
    private final List<Migration> migrations;
    private final String targetSchema;
    private final String installedBy;

    private C05MigrationVerification(List<Table> tables, List<Column> columns, List<Constraint> constraints,
            List<Index> indexes, Map<String, Set<String>> identifiers, List<Migration> migrations) {
        this(tables, columns, constraints, indexes, identifiers, migrations, SCHEMA, PRINCIPAL);
    }

    private C05MigrationVerification(List<Table> tables, List<Column> columns, List<Constraint> constraints,
            List<Index> indexes, Map<String, Set<String>> identifiers, List<Migration> migrations,
            String targetSchema, String installedBy) {
        this.tables = unique(tables, Table::name, "TABLE");
        this.columns = unique(columns, c -> new Key(c.table, c.name), "COLUMN");
        this.constraints = unique(constraints, c -> new Key(c.table, c.name), "CONSTRAINT");
        this.indexes = unique(indexes, i -> new Key(i.table, i.name), "INDEX");
        this.identifiers = identifiers;
        this.migrations = List.copyOf(migrations);
        this.targetSchema = targetSchema;
        this.installedBy = installedBy;
    }

    List<Table> businessTables() { return List.copyOf(tables.values()); }
    List<Column> businessColumns() { return List.copyOf(columns.values()); }
    List<Constraint> businessConstraints() { return List.copyOf(constraints.values()); }
    List<Index> businessIndexes() { return List.copyOf(indexes.values()); }
    List<Migration> migrations() { return migrations; }

    static C05MigrationVerification load(VerifiedMigrationResourceProvider resources) {
        return load(resources, Target.TEST);
    }

    static C05MigrationVerification load(VerifiedMigrationResourceProvider resources, Target target) {
        if (target == null || (target != Target.TEST && target != Target.CD_IT)) throw new Rejected("TARGET_NOT_ALLOWED");
        try (InputStream input = C05MigrationVerification.class.getResourceAsStream(RESOURCE)) {
            require(input != null, "EXPECTED_RESOURCE");
            var parsed = decode(input.readNBytes(RESOURCE_SIZE + 1), resources);
            return new C05MigrationVerification(parsed.businessTables(), parsed.businessColumns(),
                    parsed.businessConstraints().stream().map(c -> c.refSchema() == null ? c
                            : new Constraint(c.table(), c.name(), c.kind(), c.columns(), target.schema, c.refTable(),
                                    c.refColumns(), c.deleteRule(), c.updateRule(), c.expression())).toList(),
                    parsed.businessIndexes(), parsed.identifiers, parsed.migrations, target.schema, target.user);
        } catch (Rejected failure) {
            throw failure;
        } catch (Exception failure) {
            throw new Rejected("EXPECTED_RESOURCE");
        }
    }

    static C05MigrationVerification decode(byte[] bytes, VerifiedMigrationResourceProvider resources) {
        try {
            require(bytes.length == RESOURCE_SIZE && SHA.equals(HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes))), "EXPECTED_HASH");
            JsonNode root = new ObjectMapper().readTree(bytes);
            require("C05-expected-schema-v1".equals(root.path("format").asText()), "EXPECTED_FORMAT");
            var migrationRecords = new ArrayList<Migration>();
            for (var node : root.path("migrations")) {
                String script = node.path("file").asText();
                var resource = resources.getResource(script);
                require(resource != null, "DDL_RESOURCE");
                String sha = node.path("sha256").asText().toLowerCase(Locale.ROOT);
                try (var reader = resource.read()) {
                    var sql = new StringBuilder();
                    char[] buffer = new char[4096];
                    for (int size; (size = reader.read(buffer)) != -1;) {
                        sql.append(buffer, 0, size);
                    }
                    require(sha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(sql.toString().getBytes(StandardCharsets.UTF_8)))), "DDL_EXPECTED_HASH");
                }
                // Flyway 12.4 records the resource's relative path as the script in its history.
                migrationRecords.add(new Migration(script, resource.getRelativePath(), sha, node.path("tables").asInt(),
                        node.path("columns").asInt(), ChecksumCalculator.calculate(resource)));
            }
            return parseDesign(root, migrationRecords);
        } catch (Rejected failure) {
            throw failure;
        } catch (Exception failure) {
            throw new Rejected("EXPECTED_FORMAT");
        }
    }

    private static C05MigrationVerification parseDesign(JsonNode root, List<Migration> migrations) {
        var tables = new ArrayList<Table>();
        var columns = new ArrayList<Column>();
        var constraints = new ArrayList<Constraint>();
        var indexes = new ArrayList<Index>();
        var identifiers = new HashMap<String, Set<String>>();
        var counts = new HashMap<String, Integer>();
        for (var row : root.path("tables")) {
            String name = identifier(row.path("table").asText());
            tables.add(new Table(name, "BASE TABLE", "innodb", COLLATION, "utf8mb4"));
            identifiers.put(name, new HashSet<>());
        }
        for (var row : root.path("columns")) {
            require(identifiers.get(row.path("table").asText()).add(identifier(row.path("column").asText())),
                    "EXPECTED_DUPLICATE_COLUMN");
        }
        for (var row : root.path("columns")) {
            String table = row.path("table").asText();
            columns.add(designColumn(table, row.path("column").asText(), row.path("ordinal").asInt(),
                    row.path("sql_declaration").asText(), identifiers.get(table)));
        }
        for (var row : root.path("definitions")) {
            String table = row.path("table").asText();
            String kind = row.path("kind").asText();
            counts.merge(kind, 1, Integer::sum);
            String declaration = row.path("sql_definition").asText();
            String name = "PRIMARY";
            String body = declaration;
            if (!"PK".equals(kind)) {
                var named = match(NAMED_DEFINITION, declaration, "EXPECTED_DEFINITION");
                name = named.group(1);
                body = named.group(2);
            }
            if ("FK".equals(kind)) {
                var foreign = match(FOREIGN_KEY, body, "EXPECTED_FK");
                constraints.add(new Constraint(table, name, kind, names(foreign.group(1)), SCHEMA,
                        foreign.group(2), names(foreign.group(3)), foreign.group(4), foreign.group(5), null));
            } else if ("CHECK".equals(kind)) {
                constraints.add(new Constraint(table, name, kind, List.of(), null, null, List.of(),
                        null, null, checkExpression(parenthesized(body, "CHECK "), identifiers.get(table))));
            } else {
                String prefix = switch (kind) {
                    case "PK" -> "PRIMARY KEY ";
                    case "UNIQUE" -> "UNIQUE ";
                    case "INDEX" -> "";
                    default -> throw new Rejected("EXPECTED_DEFINITION");
                };
                List<String> keyColumns = names(parenthesized(body, prefix));
                indexes.add(designIndex(table, name, !"INDEX".equals(kind), keyColumns));
                if (!"INDEX".equals(kind)) {
                    constraints.add(new Constraint(table, name, kind, keyColumns, null, null, List.of(),
                            null, null, null));
                }
            }
        }
        require(tables.size() == 14 && columns.size() == 136 && migrations.size() == 5
                && columns.stream().filter(c -> "stored generated".equals(c.extra)).count() == 2
                && counts.equals(Map.of("PK", 14, "FK", 24, "CHECK", 55, "UNIQUE", 7, "INDEX", 26)),
                "EXPECTED_COUNTS");
        // A foreign key already covered by a declared leftmost index prefix needs no generated index.
        for (var foreign : constraints) {
            if ("FK".equals(foreign.kind) && indexes.stream().noneMatch(index ->
                    index.table.equals(foreign.table) && index.parts.size() >= foreign.columns.size()
                    && index.parts.subList(0, foreign.columns.size()).stream().map(IndexPart::column)
                            .toList().equals(foreign.columns))) {
                indexes.add(designIndex(foreign.table, foreign.name, false, foreign.columns));
            }
        }
        return new C05MigrationVerification(tables, columns, constraints, indexes, Map.copyOf(identifiers), migrations);
    }

    private static Column designColumn(String table, String name, int ordinal, String declaration, Set<String> ids) {
        var match = match(DECLARATION, declaration, "EXPECTED_COLUMN");
        String type = lower(match.group(1));
        Integer size = integer(match.group(2));
        String collation = match.group(4);
        String charset = match.group(3);
        if (charset == null && Set.of("char", "varchar", "text", "longtext").contains(type)) {
            charset = "utf8mb4";
            collation = COLLATION;
        }
        String generated = match.group(6);
        String extra = generated != null ? "stored generated" : match.group(8) != null ? "auto_increment" : "";
        Integer precision = numericPrecision(type);
        return new Column(table, name, ordinal, type, fixedLength(type) ? size : null, precision,
                precision == null ? null : 0, "time".equals(type) ? size : null, false,
                !"NOT NULL".equals(match.group(5)), nullDefault(match.group(7)), extra, charset,
                collation, generated == null ? null : expression(generated, ids));
    }

    private static Index designIndex(String table, String name, boolean unique, List<String> columns) {
        var parts = new ArrayList<IndexPart>();
        for (int i = 0; i < columns.size(); i++) {
            parts.add(new IndexPart(i + 1, columns.get(i), "A", null, null));
        }
        return new Index(table, name, unique, "BTREE", "", "", "NO", parts);
    }

    private static String parenthesized(String text, String prefix) {
        require(text.startsWith(prefix + "(") && text.endsWith(")"), "EXPECTED_DEFINITION");
        return text.substring(prefix.length() + 1, text.length() - 1);
    }

    private static List<String> names(String text) {
        return Arrays.stream(text.split(", ", -1))
                .map(name -> match(Pattern.compile("`([a-z][a-z0-9_]*)`"), name, "EXPECTED_KEY_COLUMN").group(1))
                .toList();
    }

    private static String identifier(String name) {
        require(IDENTIFIER.matcher(name).matches(), "EXPECTED_IDENTIFIER");
        return name;
    }

    private static Matcher match(Pattern pattern, String text, String reason) {
        require(text != null, reason);
        var match = pattern.matcher(text);
        require(match.matches(), reason);
        return match;
    }

    private static Integer numericPrecision(String type) {
        return switch (type) {
            case "tinyint" -> 3;
            case "int" -> 10;
            case "bigint" -> 19;
            default -> null;
        };
    }

    private static boolean fixedLength(String type) { return "char".equals(type) || "varchar".equals(type); }

    private static String nullDefault(String text) { return "NULL".equalsIgnoreCase(text) ? null : text; }

    private static String lower(String text) { return text == null ? null : text.toLowerCase(Locale.ROOT); }

    private static Integer integer(String text) { return text == null ? null : Integer.valueOf(text); }

    private static List<String> expressionTokens(String source, Set<String> ids) {
        require(source != null && !source.isBlank(), "EXPRESSION_FORMAT");
        var tokens = new ArrayList<String>();
        var matcher = EXPRESSION_TOKEN.matcher(source);
        for (int cursor = 0; cursor < source.length(); cursor = matcher.end()) {
            require(matcher.region(cursor, source.length()).lookingAt(), "EXPRESSION_FORMAT");
            String token = matcher.group();
            if (token.isBlank()) continue;
            if (token.startsWith("'")) {
                tokens.add(token);
            } else if (token.startsWith("`")) {
                String unquoted = lower(token.substring(1, token.length() - 1));
                tokens.add(ids.contains(unquoted) ? unquoted : token);
            } else {
                tokens.add(lower(token));
            }
        }
        return tokens;
    }

    private static String expression(String source, Set<String> ids) {
        var tokens = expressionTokens(source, ids);
        int depth = 0;
        for (String token : tokens) {
            if ("(".equals(token)) depth++;
            if (")".equals(token)) depth--;
            require(depth >= 0, "EXPRESSION_FORMAT");
        }
        require(depth == 0, "EXPRESSION_FORMAT");
        while (wholeParentheses(tokens)) {
            tokens = new ArrayList<>(tokens.subList(1, tokens.size() - 1));
        }
        require(!tokens.isEmpty(), "EXPRESSION_FORMAT");
        return String.join(" ", tokens);
    }

    private static String checkExpression(String source, Set<String> ids) {
        require(source != null && source.length() <= 1_024, "EXPRESSION_FORMAT");
        var tokens = expressionTokens(source, ids);
        require(tokens.size() <= 512, "EXPRESSION_FORMAT");
        return new CheckParser(tokens, ids).parse();
    }

    /** Grammar restricted to the deterministic predicates and scalar values used by the fixed DDL. */
    private static final class CheckParser {
        private static final Set<String> FUNCTIONS = Set.of("char_length", "trim", "second", "json_valid");
        private static final Set<String> COMPARISONS = Set.of("=", "<>", "!=", "<", ">", "<=", ">=", "regexp");
        private static final Pattern NUMBER = Pattern.compile("[0-9]+");
        private final List<String> tokens;
        private final Set<String> identifiers;
        private int cursor;

        private record Node(String text, boolean predicate, String operator, List<Node> operands) {
            Node(String text, boolean predicate) {
                this(text, predicate, null, List.of());
            }

            String render() {
                if (operator == null) return text;
                return "(" + String.join(" " + operator + " ", operands.stream().map(Node::render).toList()) + ")";
            }
        }

        CheckParser(List<String> tokens, Set<String> identifiers) {
            this.tokens = tokens;
            this.identifiers = identifiers;
        }

        String parse() {
            Node node = disjunction(0);
            require(node.predicate && cursor == tokens.size(), "EXPRESSION_FORMAT");
            return node.render();
        }

        private Node disjunction(int depth) {
            return logical("or", () -> conjunction(depth));
        }

        private Node conjunction(int depth) {
            return logical("and", () -> predicate(depth));
        }

        private Node logical(String operator, java.util.function.Supplier<Node> operand) {
            Node first = operand.get();
            if (!take(operator)) return first;
            var terms = new ArrayList<Node>();
            append(terms, operator, first);
            do {
                append(terms, operator, operand.get());
            } while (take(operator));
            return new Node(null, true, operator, terms);
        }

        private static void append(List<Node> terms, String operator, Node node) {
            require(node.predicate, "EXPRESSION_FORMAT");
            // AND and OR are individually associative. Preserve operand order and mixed groupings.
            if (operator.equals(node.operator)) terms.addAll(node.operands);
            else terms.add(node);
        }

        private Node predicate(int depth) {
            Node left = primary(depth);
            String operator = peek();
            if (COMPARISONS.contains(operator)) {
                cursor++;
                return new Node(value(left) + " " + operator + " " + value(primary(depth)), true);
            }
            if (take("is")) {
                boolean not = take("not");
                expect("null");
                return new Node(value(left) + (not ? " is not null" : " is null"), true);
            }
            if (take("between")) {
                String lower = value(primary(depth));
                expect("and"); // This AND separates the bounds; it is not a logical connective.
                return new Node(value(left) + " between " + lower + " and " + value(primary(depth)), true);
            }
            if (take("in")) {
                expect("(");
                var members = new ArrayList<String>();
                do {
                    members.add(value(primary(depth)));
                } while (take(","));
                expect(")");
                return new Node(value(left) + " in (" + String.join(", ", members) + ")", true);
            }
            return left;
        }

        private Node primary(int depth) {
            require(depth <= 32, "EXPRESSION_FORMAT");
            if (take("(")) {
                Node grouped = disjunction(depth + 1);
                expect(")");
                return grouped;
            }
            String token = peek();
            require(!token.isEmpty(), "EXPRESSION_FORMAT");
            cursor++;
            if (FUNCTIONS.contains(token) && take("(")) {
                String argument = value(primary(depth + 1));
                expect(")");
                return new Node(token + "(" + argument + ")", false);
            }
            require(identifiers.contains(token) || token.startsWith("'") || NUMBER.matcher(token).matches(),
                    "EXPRESSION_FORMAT");
            return new Node(token, false);
        }

        private static String value(Node node) {
            require(!node.predicate, "EXPRESSION_FORMAT");
            return node.text;
        }

        private String peek() {
            return cursor == tokens.size() ? "" : tokens.get(cursor);
        }

        private boolean take(String token) {
            if (!token.equals(peek())) return false;
            cursor++;
            return true;
        }

        private void expect(String token) {
            require(take(token), "EXPRESSION_FORMAT");
        }
    }

    private static boolean wholeParentheses(List<String> tokens) {
        if (tokens.size() < 3 || !"(".equals(tokens.getFirst()) || !")".equals(tokens.getLast())) return false;
        int depth = 1;
        for (int i = 1; i < tokens.size() - 1; i++) {
            String token = tokens.get(i);
            if ("(".equals(token)) depth++;
            if (")".equals(token) && --depth == 0) return false;
        }
        return true;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new Rejected(reason);
    }

    private static <K, V> Map<K, V> unique(List<V> values, Function<V, K> key, String category) {
        var result = new LinkedHashMap<K, V>();
        for (var value : values) {
            require(result.putIfAbsent(key.apply(value), value) == null, category + "_DUPLICATE");
        }
        return Map.copyOf(result);
    }

    void requireEmpty(DataSource source) {
        try (Connection connection = source.getConnection()) {
            require(readTables(connection).isEmpty(), "T06_SCHEMA_NOT_EMPTY");
        } catch (Rejected failure) {
            throw failure;
        } catch (SQLException | RuntimeException failure) {
            throw new Rejected("T06_SCHEMA_READ");
        }
    }

    Snapshot read(DataSource source) {
        return read(source, DatabaseEnvironment.HOME);
    }

    // Only the fixed migration entry supplies SCHOOL, after the source verifies its physical identity.
    Snapshot read(DataSource source, DatabaseEnvironment environment) {
        Objects.requireNonNull(environment);
        try (Connection connection = source.getConnection()) {
            var tableRows = readTables(connection);
            compareTables(tableRows);
            var columnRows = query(connection, """
                    SELECT TABLE_NAME,COLUMN_NAME,ORDINAL_POSITION,DATA_TYPE,COLUMN_TYPE,
                           CHARACTER_MAXIMUM_LENGTH,NUMERIC_PRECISION,NUMERIC_SCALE,DATETIME_PRECISION,
                           IS_NULLABLE,COLUMN_DEFAULT,EXTRA,CHARACTER_SET_NAME,COLLATION_NAME,GENERATION_EXPRESSION
                    FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = '%s'
                    """.formatted(targetSchema), this::readColumn);
            var constraintRows = readConstraints(connection);
            var indexRows = readIndexes(connection, environment);
            var rowCounts = new HashMap<String, Long>();
            for (String table : tables.keySet()) {
                // These names are from the hashed resource and validated as identifiers during load.
                var counts = query(connection, "SELECT COUNT(*) FROM `" + targetSchema + "`.`" + table + "`",
                        row -> row.getObject(1, Long.class));
                require(counts.size() == 1 && counts.getFirst() != null, "ROW_COUNT_READ_" + table);
                rowCounts.put(table, counts.getFirst());
            }
            var history = query(connection, """
                    SELECT installed_rank,version,description,type,script,checksum,installed_by,installed_on,
                           execution_time,success
                    FROM %s.flyway_schema_history
                    ORDER BY installed_rank
                    """.formatted(targetSchema), row -> new History(number(row, 1), row.getString(2), row.getString(3), row.getString(4),
                            row.getString(5), row.getObject(6, Integer.class), row.getString(7), row.getString(8),
                            row.getObject(9, Integer.class), flag(row, 10) == 1));
            return new Snapshot(tableRows, columnRows, constraintRows, indexRows, rowCounts, history);
        } catch (Rejected failure) {
            throw failure;
        } catch (SQLException | RuntimeException failure) {
            throw new Rejected("METADATA_READ");
        }
    }

    private List<Table> readTables(Connection connection) throws SQLException {
        return query(connection, """
                SELECT t.TABLE_NAME,t.TABLE_TYPE,t.ENGINE,t.TABLE_COLLATION,c.CHARACTER_SET_NAME
                FROM information_schema.TABLES AS t
                LEFT JOIN information_schema.COLLATION_CHARACTER_SET_APPLICABILITY AS c
                    ON c.COLLATION_NAME = t.TABLE_COLLATION
                WHERE t.TABLE_SCHEMA = '%s'
                """.formatted(targetSchema), row -> new Table(row.getString(1), row.getString(2), lower(row.getString(3)), row.getString(4),
                        row.getString(5)));
    }

    private Column readColumn(ResultSet row) throws SQLException {
        String table = row.getString(1);
        String name = row.getString(2);
        String type = lower(row.getString(4));
        String declaration = lower(row.getString(5));
        Integer length = null;
        String extra = lower(row.getString(12));
        String generated = row.getString(15);
        String identity = HISTORY.equals(table) ? "HISTORY" : safeKey(new Key(table, name), columns);
        var parsed = match(COLUMN_TYPE, declaration, "COLUMN_TYPE_" + identity);
        require(parsed.group(1).equals(type), "COLUMN_TYPE_" + identity);
        boolean unsigned = parsed.group(3) != null;
        Integer size = integer(parsed.group(2));
        if (fixedLength(type)) {
            length = row.getObject(6, Integer.class);
            require(size != null && size.equals(length), "COLUMN_LENGTH_" + identity);
        } else if ("time".equals(type) || "timestamp".equals(type)) {
            require(Objects.equals(size == null ? Integer.valueOf(0) : size, row.getObject(9, Integer.class)),
                    "COLUMN_PRECISION_" + identity);
        } else if (size != null) {
            // The fixed DDL does not declare integer display widths. Accept MariaDB's default
            // signed widths and the BOOL alias used by the Flyway management table.
            int defaultWidth = switch (type) {
                case "bigint" -> 20;
                case "int" -> 11;
                case "tinyint" -> HISTORY.equals(table) && "success".equals(name) ? 1 : 4;
                default -> 0;
            };
            require(defaultWidth != 0 && size == defaultWidth, "COLUMN_DISPLAY_WIDTH_" + identity);
        }
        if (generated != null && !generated.isEmpty()) {
            generated = columnExpression(generated, table, identity);
        } else {
            generated = null;
        }
        String nullable = row.getString(10);
        require("YES".equals(nullable) || "NO".equals(nullable), "COLUMN_NULLABILITY_FORMAT");
        String defaultValue = nullDefault(row.getString(11));
        if (HISTORY.equals(table) && "installed_on".equals(name)
                && ("current_timestamp".equals(lower(defaultValue)) || "current_timestamp()".equals(lower(defaultValue)))) {
            defaultValue = "current_timestamp()";
        }
        return new Column(table, name, number(row, 3), type, length, row.getObject(7, Integer.class),
                row.getObject(8, Integer.class), row.getObject(9, Integer.class), unsigned, "YES".equals(nullable),
                defaultValue, extra, row.getString(13), row.getString(14), generated);
    }

    private String columnExpression(String source, String table, String identity) {
        try {
            return expression(source, identifiers.getOrDefault(table, Set.of()));
        } catch (Rejected failure) {
            throw new Rejected("EXPRESSION_FORMAT_" + identity);
        }
    }

    private record KeyColumn(Key key, int ordinal, String column, String refSchema, String refTable,
            String refColumn, Integer refOrdinal) { }
    private record Reference(Key key, String deleteRule, String updateRule, String refTable,
            String uniqueSchema, String matchOption) { }
    private record Check(Key key, String expression) { }

    private List<Constraint> readConstraints(Connection connection) throws SQLException {
        var keyColumns = group(query(connection, """
                SELECT TABLE_NAME,CONSTRAINT_NAME,ORDINAL_POSITION,COLUMN_NAME,REFERENCED_TABLE_SCHEMA,
                       REFERENCED_TABLE_NAME,REFERENCED_COLUMN_NAME,POSITION_IN_UNIQUE_CONSTRAINT
                FROM information_schema.KEY_COLUMN_USAGE
                WHERE CONSTRAINT_SCHEMA = '%s'
                  AND TABLE_SCHEMA = '%s'
                ORDER BY TABLE_NAME,CONSTRAINT_NAME,ORDINAL_POSITION
                """.formatted(targetSchema, targetSchema), row -> new KeyColumn(key(row), number(row, 3), row.getString(4), row.getString(5),
                        row.getString(6), row.getString(7), row.getObject(8, Integer.class))), KeyColumn::key);
        var references = new HashMap<>(unique(query(connection, """
                SELECT TABLE_NAME,CONSTRAINT_NAME,DELETE_RULE,UPDATE_RULE,REFERENCED_TABLE_NAME,
                       UNIQUE_CONSTRAINT_SCHEMA,MATCH_OPTION
                FROM information_schema.REFERENTIAL_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = '%s'
                """.formatted(targetSchema), row -> new Reference(key(row), row.getString(3), row.getString(4), row.getString(5),
                        row.getString(6), row.getString(7))), Reference::key, "FK"));
        var checks = new HashMap<>(unique(query(connection, """
                SELECT TABLE_NAME,CONSTRAINT_NAME,CHECK_CLAUSE
                FROM information_schema.CHECK_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = '%s'
                """.formatted(targetSchema), row -> new Check(key(row), row.getString(3))), Check::key, "CHECK"));
        var result = query(connection, """
                SELECT TABLE_NAME,CONSTRAINT_NAME,CONSTRAINT_TYPE
                FROM information_schema.TABLE_CONSTRAINTS
                WHERE CONSTRAINT_SCHEMA = '%s'
                  AND TABLE_SCHEMA = '%s'
                """.formatted(targetSchema, targetSchema), row -> {
                    var key = key(row);
                    String kind = switch (row.getString(3)) {
                        case "PRIMARY KEY" -> "PK";
                        case "FOREIGN KEY" -> "FK";
                        case "UNIQUE" -> "UNIQUE";
                        case "CHECK" -> "CHECK";
                        default -> throw new Rejected("CONSTRAINT_TYPE");
                    };
                    return readConstraint(key, kind, keyColumns.remove(key), references.remove(key), checks.remove(key));
                });
        require(keyColumns.isEmpty() && references.isEmpty() && checks.isEmpty(), "CONSTRAINT_ORPHAN");
        return result;
    }

    private Constraint readConstraint(Key key, String kind, List<KeyColumn> keys, Reference ref, Check check) {
        String identity = safeKey(key, constraints);
        if ("CHECK".equals(kind)) {
            require(keys == null && ref == null && check != null, "CHECK_DETAILS_" + identity);
            String expression;
            try {
                expression = checkExpression(check.expression, identifiers.getOrDefault(key.table, Set.of()));
            } catch (Rejected failure) {
                throw new Rejected("EXPRESSION_FORMAT_" + identity);
            }
            return new Constraint(key.table, key.name, kind, List.of(), null, null, List.of(), null, null,
                    expression);
        }
        require(keys != null && !keys.isEmpty() && check == null, "KEY_DETAILS_" + identity);
        boolean foreign = "FK".equals(kind);
        require(foreign == (ref != null), "FK_DETAILS_" + identity);
        for (int i = 0; i < keys.size(); i++) {
            var part = keys.get(i);
            require(part.ordinal == i + 1 && part.column != null, "KEY_ORDINAL_" + identity);
            if (foreign) {
                require(targetSchema.equals(part.refSchema) && targetSchema.equals(ref.uniqueSchema)
                        && Objects.equals(part.refTable, ref.refTable) && part.refColumn != null
                        && Objects.equals(part.refOrdinal, i + 1) && "NONE".equals(ref.matchOption),
                        "FK_REFERENCE_" + identity);
            } else {
                require(part.refSchema == null && part.refTable == null && part.refColumn == null
                        && part.refOrdinal == null, "KEY_REFERENCE_" + identity);
            }
        }
        return new Constraint(key.table, key.name, kind, keys.stream().map(KeyColumn::column).toList(),
                foreign ? targetSchema : null, foreign ? ref.refTable : null,
                foreign ? keys.stream().map(KeyColumn::refColumn).toList() : List.of(),
                foreign ? ref.deleteRule : null, foreign ? ref.updateRule : null, null);
    }

    private record IndexRow(Key key, boolean unique, String type, String comment, String indexComment,
            String ignored, IndexPart part) { }

    private List<Index> readIndexes(Connection connection, DatabaseEnvironment environment) throws SQLException {
        String sql = """
                SELECT TABLE_NAME,INDEX_NAME,NON_UNIQUE,INDEX_TYPE,COMMENT,INDEX_COMMENT,IGNORED,
                       SEQ_IN_INDEX,COLUMN_NAME,COLLATION,SUB_PART,PACKED
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = '%s' AND INDEX_SCHEMA = '%s'
                ORDER BY TABLE_NAME,INDEX_NAME,SEQ_IN_INDEX
                """.formatted(targetSchema, targetSchema);
        // MariaDB 10.4.32 has no ignored-index feature (introduced in 10.6).
        // SCHOOL is the fixed, independently verified server contract, not a fallback on SQL errors.
        if (environment == DatabaseEnvironment.SCHOOL) {
            sql = sql.replace("INDEX_COMMENT,IGNORED,", "INDEX_COMMENT,'NO' AS IGNORED,");
        }
        var rows = group(query(connection, sql, row -> new IndexRow(key(row), flag(row, 3) == 0, row.getString(4), row.getString(5),
                        row.getString(6), row.getString(7), new IndexPart(number(row, 8), row.getString(9),
                                row.getString(10), row.getObject(11, Integer.class), row.getString(12)))),
                IndexRow::key);
        var result = new ArrayList<Index>();
        rows.forEach((key, parts) -> {
            var head = parts.getFirst();
            for (int i = 0; i < parts.size(); i++) {
                var row = parts.get(i);
                require(row.part.ordinal == i + 1 && row.part.column != null && row.unique == head.unique
                        && Objects.equals(row.type, head.type) && Objects.equals(row.comment, head.comment)
                        && Objects.equals(row.indexComment, head.indexComment) && Objects.equals(row.ignored, head.ignored),
                        "INDEX_PART");
            }
            result.add(new Index(key.table, key.name, head.unique, head.type, head.comment, head.indexComment,
                    head.ignored, parts.stream().map(IndexRow::part).toList()));
        });
        return result;
    }

    private static int number(ResultSet row, int column) throws SQLException {
        Integer value = row.getObject(column, Integer.class);
        require(value != null, "METADATA_REQUIRED_NUMBER");
        return value;
    }

    private static int flag(ResultSet row, int column) throws SQLException {
        int value = number(row, column);
        require(value == 0 || value == 1, "METADATA_FLAG");
        return value;
    }

    private static Key key(ResultSet row) throws SQLException {
        return new Key(row.getString(1), row.getString(2));
    }

    private static <K, V> Map<K, List<V>> group(List<V> rows, Function<V, K> key) {
        var result = new HashMap<K, List<V>>();
        for (var row : rows) result.computeIfAbsent(key.apply(row), ignored -> new ArrayList<>()).add(row);
        return result;
    }

    @FunctionalInterface
    private interface RowReader<T> { T read(ResultSet row) throws SQLException; }

    private static <T> List<T> query(Connection connection, String sql, RowReader<T> mapper) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(5);
            try (var rows = statement.executeQuery(sql)) {
                var result = new ArrayList<T>();
                while (rows.next()) result.add(mapper.read(rows));
                return result;
            }
        }
    }

    private static String safeKey(Key key, Map<Key, ?> expected) {
        return expected.containsKey(key) ? key.table + "." + key.name : "UNKNOWN";
    }

    private Table compareTables(List<Table> actual) {
        var observed = new HashMap<>(unique(actual, Table::name, "TABLE"));
        var historyTable = observed.remove(HISTORY);
        require(historyTable != null && "BASE TABLE".equals(historyTable.type)
                && "innodb".equals(historyTable.engine) && historyTable.charset != null
                && !historyTable.charset.isBlank() && historyTable.collation != null
                && !historyTable.collation.isBlank(), "HISTORY_TABLE");
        tables.forEach((name, table) -> require(table.equals(observed.remove(name)), "TABLE_" + name));
        require(observed.isEmpty(), "TABLE_EXTRA");
        return historyTable;
    }

    private static <V> void compare(Map<Key, V> expected, Map<Key, V> actual, String category) {
        var business = new HashMap<>(actual);
        business.keySet().removeIf(key -> HISTORY.equals(key.table));
        expected.forEach((key, value) -> {
            V observed = business.remove(key);
            String identity = key.table + "." + key.name;
            require(observed != null, category + "_MISSING_" + identity);
            require(value.equals(observed), difference(category, value, observed) + "_" + identity);
        });
        require(business.isEmpty(), category + "_EXTRA");
    }

    private static String difference(String category, Object expected, Object actual) {
        if (!(expected instanceof Column e) || !(actual instanceof Column a)) return category;
        if (e.ordinal != a.ordinal) return "COLUMN_ORDINAL";
        if (!Objects.equals(e.type, a.type)) return "COLUMN_TYPE";
        if (!Objects.equals(e.length, a.length)) return "COLUMN_LENGTH";
        if (!Objects.equals(e.precision, a.precision) || !Objects.equals(e.scale, a.scale)
                || !Objects.equals(e.timePrecision, a.timePrecision)) return "COLUMN_PRECISION";
        if (e.unsigned != a.unsigned) return "COLUMN_SIGN";
        if (e.nullable != a.nullable) return "COLUMN_NULLABILITY";
        if (!Objects.equals(e.defaultValue, a.defaultValue)) return "COLUMN_DEFAULT";
        if (!Objects.equals(e.extra, a.extra)) return "COLUMN_EXTRA";
        if (!Objects.equals(e.charset, a.charset) || !Objects.equals(e.collation, a.collation)) return "COLUMN_COLLATION";
        return "COLUMN_EXPRESSION";
    }

    void verify(Snapshot observed) {
        Table historyTable = compareTables(observed.tables);
        compare(columns, unique(observed.columns, c -> new Key(c.table, c.name), "COLUMN"), "COLUMN");
        compare(constraints, unique(observed.constraints, c -> new Key(c.table, c.name), "CONSTRAINT"), "CONSTRAINT");
        verifyHistoryStructure(historyTable, observed.columns, observed.constraints);
        var observedIndexes = unique(observed.indexes, i -> new Key(i.table, i.name), "INDEX");
        compare(indexes, observedIndexes, "INDEX");
        for (var index : List.of(designIndex(HISTORY, "PRIMARY", true, List.of("installed_rank")),
                designIndex(HISTORY, HISTORY + "_s_idx", false, List.of("success")))) {
            require(index.equals(observedIndexes.get(new Key(HISTORY, index.name))), "HISTORY_INDEX");
        }
        require(observedIndexes.keySet().stream().filter(key -> HISTORY.equals(key.table)).count() == 2,
                "HISTORY_INDEX_EXTRA");
        require(tables.keySet().equals(observed.rowCounts.keySet()), "ROW_COUNT_TABLES");
        observed.rowCounts.forEach((table, count) -> require(count == 0, "BUSINESS_ROWS_" + table));
        require(observed.history.size() == migrations.size(), "HISTORY_COUNT");
        for (int i = 0; i < migrations.size(); i++) {
            var row = observed.history.get(i);
            var migration = migrations.get(i);
            String version = migration.script.substring(1, 4);
            String description = migration.script.substring(6, migration.script.length() - 4).replace('_', ' ');
            require(row.rank == i + 1 && version.equals(row.version) && row.success
                    && "SQL".equals(row.type) && migration.historyScript.equals(row.script)
                    && description.equals(row.description) && installedBy.equals(row.installedBy)
                    && row.installedOn != null && !row.installedOn.isBlank()
                    && row.executionTime != null && row.executionTime >= 0, "HISTORY_ROW_V" + version);
            require(Objects.equals(migration.checksum, row.checksum), "HISTORY_CHECKSUM_V" + version);
        }
    }

    private static void verifyHistoryStructure(Table table, List<Column> columns, List<Constraint> constraints) {
        // Flyway 12.4.0 MySQLDatabase#getRawCreateScript does not specify a charset/collation.
        // Its VARCHAR columns inherit the actual management-table defaults.
        var expected = List.of(
                historyColumn(table, "installed_rank", 1, "int", null, false, null),
                historyColumn(table, "version", 2, "varchar", 50, true, null),
                historyColumn(table, "description", 3, "varchar", 200, false, null),
                historyColumn(table, "type", 4, "varchar", 20, false, null),
                historyColumn(table, "script", 5, "varchar", 1000, false, null),
                historyColumn(table, "checksum", 6, "int", null, true, null),
                historyColumn(table, "installed_by", 7, "varchar", 100, false, null),
                historyColumn(table, "installed_on", 8, "timestamp", null, false, "current_timestamp()"),
                historyColumn(table, "execution_time", 9, "int", null, false, null),
                historyColumn(table, "success", 10, "tinyint", null, false, null));
        var actual = unique(columns.stream().filter(c -> HISTORY.equals(c.table)).toList(), Column::name, "HISTORY_COLUMN");
        require(actual.size() == expected.size(), "HISTORY_COLUMN_COUNT");
        for (var column : expected) {
            require(column.equals(actual.get(column.name)), "HISTORY_COLUMN_" + column.name);
        }
        var primary = new Constraint(HISTORY, "PRIMARY", "PK", List.of("installed_rank"),
                null, null, List.of(), null, null, null);
        require(constraints.stream().filter(c -> HISTORY.equals(c.table)).toList().equals(List.of(primary)),
                "HISTORY_PRIMARY_KEY");
    }

    private static Column historyColumn(Table table, String name, int ordinal, String type,
            Integer length, boolean nullable, String defaultValue) {
        Integer precision = numericPrecision(type);
        return new Column(HISTORY, name, ordinal, type, length, precision, precision == null ? null : 0,
                "timestamp".equals(type) ? 0 : null, false, nullable, defaultValue, "",
                length == null ? null : table.charset, length == null ? null : table.collation, null);
    }

    private static <T> Map<T, Integer> frequencies(List<T> values) {
        var result = new HashMap<T, Integer>();
        for (var value : values) result.merge(value, 1, Integer::sum);
        return result;
    }

    private static void unchanged(Snapshot before, Snapshot after) {
        require(frequencies(before.tables).equals(frequencies(after.tables))
                && frequencies(before.columns).equals(frequencies(after.columns))
                && frequencies(before.constraints).equals(frequencies(after.constraints))
                && frequencies(before.indexes).equals(frequencies(after.indexes))
                && before.rowCounts.equals(after.rowCounts), "T07_STRUCTURE_CHANGED");
        require(before.history.equals(after.history), "T07_HISTORY_CHANGED");
    }

    interface Backend {
        void requireEmpty();
        int migrate();
        Snapshot snapshot();
        void validate();
        default void requireNoPending() { throw new Rejected("RESUME_PENDING_CHECK_REQUIRED"); }
    }

    /** A failed check consumes this run. T07 must be explicitly accepted after a passed T06. */
    final class Run {
        private final Backend backend;
        private Snapshot initial;
        private boolean started;
        private boolean resumed;

        Run(Backend backend) { this.backend = Objects.requireNonNull(backend); }

        synchronized int t06() {
            require(!started, "T06_ALREADY_ATTEMPTED");
            started = true;
            backend.requireEmpty();
            int applied = backend.migrate();
            require(applied == 5, "T06_APPLIED_COUNT");
            Snapshot snapshot = backend.snapshot();
            verify(snapshot);
            initial = snapshot;
            return applied;
        }

        synchronized int resumeExisting(boolean approved) {
            require(approved && !started, "RESUME_NOT_APPROVED_OR_ALREADY_ATTEMPTED");
            started = true;
            Snapshot snapshot = backend.snapshot();
            verify(snapshot);
            initial = snapshot;
            resumed = true;
            return 0; // No first migration was executed by this run.
        }

        synchronized int t07(boolean approved) {
            require(approved && initial != null, "T07_NOT_APPROVED");
            Snapshot baseline = initial;
            initial = null;
            Snapshot before = backend.snapshot();
            verify(before);
            unchanged(baseline, before);
            if (resumed) backend.requireNoPending();
            int applied = backend.migrate();
            require(applied == 0, "T07_APPLIED_COUNT");
            Snapshot after = backend.snapshot();
            verify(after);
            unchanged(before, after);
            backend.validate();
            return applied;
        }
    }
}
