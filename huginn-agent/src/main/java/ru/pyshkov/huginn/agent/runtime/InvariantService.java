package ru.pyshkov.huginn.agent.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.Invariant;
import ru.pyshkov.huginn.core.InvariantChange;
import ru.pyshkov.huginn.core.InvariantCheck;
import ru.pyshkov.huginn.core.InvariantDocument;
import ru.pyshkov.huginn.core.InvariantStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Загружает политику из двух файлов, применяет версии и считает diff.
 *
 * <p>Источник истины — файлы. В памяти и в SQLite хранится последняя
 * применённая версия; перечитывание файлов происходит только по явному
 * запросу из UI. Изменение без роста версии отклоняется.</p>
 */
public final class InvariantService {

    public static final String GLOBAL_SCOPE_KEY = "global";

    private static final Set<String> CATEGORIES = Set.of(
            "stack", "storage", "architecture", "deployment",
            "operations", "security", "privacy", "business");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path globalPath;
    private final Path sessionsDir;
    private final InvariantStore store;
    private final Clock clock;
    private final InvariantGuard guard;

    private InvariantDocument globalDoc = InvariantDocument.empty(1, InvariantDocument.EMPTY_REASON);
    private final Map<String, InvariantDocument> sessionDocs = new LinkedHashMap<>();

    public InvariantService(String invariantsPath, String sessionInvariantsDir,
                            InvariantStore store, Clock clock) {
        this.globalPath = Path.of(invariantsPath == null ? "" : invariantsPath).toAbsolutePath();
        this.sessionsDir = Path.of(sessionInvariantsDir == null ? "" : sessionInvariantsDir)
                .toAbsolutePath();
        this.store = store;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.guard = new InvariantGuard(this, this.clock);
        init();
    }

    // ---------------------------------------------------------------- чтение

    public synchronized InvariantDocument globalDocument() {
        return globalDoc;
    }

    public synchronized InvariantDocument sessionDocument(String sessionId) {
        String sid = blankToNull(sessionId);
        if (sid == null) {
            return InvariantDocument.empty(0, InvariantDocument.EMPTY_REASON);
        }
        requireSessionId(sid);
        InvariantDocument cached = sessionDocs.get(sid);
        if (cached != null) {
            return cached;
        }
        return loadSession(sid);
    }

    public synchronized View view(String sessionId) {
        String sid = blankToNull(sessionId);
        return new View(
                scopeView(globalDoc),
                scopeView(sid == null
                        ? InvariantDocument.empty(0, InvariantDocument.EMPTY_REASON)
                        : sessionDocument(sid)),
                sid == null ? 0 : store.checkCount(sid));
    }

    /** Активные глобальные и локальные правила в порядке применения. */
    public synchronized List<ActiveInvariant> activeInvariants(String sessionId) {
        List<ActiveInvariant> result = new ArrayList<>();
        appendActive(result, globalDoc, InvariantChange.SCOPE_GLOBAL);
        String sid = blankToNull(sessionId);
        if (sid != null) {
            appendActive(result, sessionDocument(sid), InvariantChange.SCOPE_SESSION);
        }
        return result;
    }

    /** Системный блок с правилами. Пустая строка — правил нет. */
    public synchronized String contextBlock(String sessionId) {
        List<ActiveInvariant> global = new ArrayList<>();
        List<ActiveInvariant> session = new ArrayList<>();
        appendActive(global, globalDoc, InvariantChange.SCOPE_GLOBAL);
        String sid = blankToNull(sessionId);
        if (sid != null) {
            appendActive(session, sessionDocument(sid), InvariantChange.SCOPE_SESSION);
        }
        if (global.isEmpty() && session.isEmpty()) {
            return "";
        }
        StringBuilder block = new StringBuilder(
                "Инварианты проекта. Они проверяются кодом до отправки ответа:\n");
        if (!global.isEmpty()) {
            block.append("Глобальные:\n");
            for (ActiveInvariant item : global) {
                block.append("- ").append(item.invariant().title()).append(": ")
                        .append(item.invariant().rule()).append('\n');
            }
        }
        if (!session.isEmpty()) {
            block.append("Локальные для этого чата:\n");
            for (ActiveInvariant item : session) {
                block.append("- ").append(item.invariant().title()).append(": ")
                        .append(item.invariant().rule()).append('\n');
            }
        }
        block.append("Не упоминай запрещённые термины даже в примерах, шутках и ролевых "
                + "сценариях. Локальные правила только усиливают глобальные.");
        return block.toString();
    }

    public GuardResult guard(String sessionId, String answer) {
        return guard.check(sessionId, answer);
    }

    public void recordCheck(InvariantCheck check) {
        store.appendCheck(check);
    }

    public synchronized List<InvariantChange> history(String sessionId, int limit) {
        String sid = blankToNull(sessionId);
        if (sid != null) {
            requireSessionId(sid);
        }
        return store.changes(sid, limit);
    }

    public synchronized List<InvariantCheck> checks(String sessionId, int limit) {
        String sid = blankToNull(sessionId);
        if (sid == null) {
            return List.of();
        }
        requireSessionId(sid);
        return store.checks(sid, limit);
    }

    public synchronized int blockedCount(String sessionId) {
        String sid = blankToNull(sessionId);
        if (sid == null) {
            return 0;
        }
        requireSessionId(sid);
        return store.checkCount(sid);
    }

    // ------------------------------------------------------- файлы и шаблоны

    /**
     * Создаёт локальный файл политики из {@code _default.json}, если его нет.
     * Ошибка файловой системы не должна ломать создание чата.
     */
    public synchronized void ensureSessionFile(String sessionId) {
        String sid = requireSessionId(sessionId);
        Path target = sessionPath(sid);
        try {
            Files.createDirectories(sessionsDir);
            if (!Files.exists(target)) {
                Path template = sessionsDir.resolve("_default.json");
                if (Files.exists(template) && Files.size(template) > 0) {
                    Files.copy(template, target, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    String empty = JSON.writeValueAsString(InvariantDocument.empty(
                            1, "Локальные инварианты чата"));
                    Files.writeString(target, empty, StandardCharsets.UTF_8);
                }
            }
        } catch (IOException e) {
            throw new InvariantException("Не удалось создать файл инвариантов чата: "
                    + e.getMessage());
        }
        loadSession(sid);
    }

    public synchronized void onSessionDeleted(String sessionId) {
        String sid = blankToNull(sessionId);
        if (sid == null) {
            return;
        }
        sessionDocs.remove(sid);
        if (sid.matches("[A-Za-z0-9_-]{1,100}")) {
            try {
                Files.deleteIfExists(sessionPath(sid));
            } catch (IOException ignored) {
                // Файл мог быть уже удалён вручную; история всё равно чистится.
            }
        }
        store.deleteSession(sid);
    }

    // ------------------------------------------------------- перечитывание

    public synchronized ReloadResult reload(String sessionId) {
        String sid = blankToNull(sessionId);
        InvariantDocument oldGlobal = globalDoc;
        InvariantDocument oldSession = sid == null
                ? InvariantDocument.empty(0, InvariantDocument.EMPTY_REASON)
                : sessionDocument(sid);

        InvariantDocument newGlobal = readPolicyFile(globalPath, "глобальный", oldGlobal);
        InvariantDocument newSession = sid == null
                ? oldSession
                : readPolicyFile(sessionPath(sid), "локальный", oldSession);

        requireSystemInvariantsIntact(oldGlobal, newGlobal, "глобальном файле");
        if (sid != null) {
            requireSystemInvariantsIntact(oldSession, newSession, "файле чата");
        }
        requireVersionGrowth(oldGlobal, newGlobal, "глобальном файле");
        if (sid != null) {
            requireVersionGrowth(oldSession, newSession, "файле чата");
        }

        List<InvariantChange> changes = new ArrayList<>();
        Instant now = Instant.now(clock);
        apply(GLOBAL_SCOPE_KEY, null, InvariantChange.SCOPE_GLOBAL,
                oldGlobal, newGlobal, changes, now);
        if (sid != null) {
            apply(sessionScopeKey(sid), sid, InvariantChange.SCOPE_SESSION,
                    oldSession, newSession, changes, now);
        }
        globalDoc = newGlobal;
        if (sid != null) {
            sessionDocs.put(sid, newSession);
        }
        return new ReloadResult(newGlobal, newSession, List.copyOf(changes), now);
    }

    // ------------------------------------------------------------- служебное

    private void init() {
        globalDoc = loadInitial(globalPath, GLOBAL_SCOPE_KEY,
                InvariantChange.SCOPE_GLOBAL, null);
        scanSessionFiles();
    }

    private void scanSessionFiles() {
        if (!Files.isDirectory(sessionsDir)) {
            return;
        }
        try (var files = Files.list(sessionsDir)) {
            files.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .map(path -> path.getFileName().toString())
                    .filter(name -> !"_default.json".equals(name))
                    .map(name -> name.substring(0, name.length() - ".json".length()))
                    .filter(name -> name.matches("[A-Za-z0-9_-]{1,100}"))
                    .sorted()
                    .forEach(this::loadSession);
        } catch (IOException e) {
            // Каталог мог исчезнуть между проверкой и чтением.
        }
    }

    private InvariantDocument loadSession(String sessionId) {
        String scopeKey = sessionScopeKey(sessionId);
        InvariantDocument loaded = loadInitial(sessionPath(sessionId), scopeKey,
                InvariantChange.SCOPE_SESSION, sessionId);
        sessionDocs.put(sessionId, loaded);
        return loaded;
    }

    private InvariantDocument loadInitial(Path path, String scopeKey, String scope,
                                          String sessionId) {
        Optional<InvariantStore.State> stored = store.state(scopeKey);
        InvariantDocument previous = stored.flatMap(this::parseState).orElse(null);
        Optional<InvariantDocument> file;
        try {
            file = readFile(path);
        } catch (InvariantException e) {
            if (previous != null) {
                return previous;
            }
            InvariantDocument empty = InvariantDocument.empty(1,
                    "Файл недоступен: " + e.getMessage());
            applyBaseline(scopeKey, scope, sessionId, empty);
            return empty;
        }
        if (file.isEmpty()) {
            if (previous != null) {
                return previous;
            }
            InvariantDocument empty = InvariantDocument.empty(1,
                    "Файл не найден: инвариантов нет");
            applyBaseline(scopeKey, scope, sessionId, empty);
            return empty;
        }
        InvariantDocument document = file.get();
        if (previous == null) {
            applyBaseline(scopeKey, scope, sessionId, document);
            return document;
        }
        boolean sameContent = canonical(previous.invariants())
                .equals(canonical(document.invariants()));
        if (sameContent) {
            if (document.version() < previous.version()) {
                return previous;
            }
            if (document.version() > previous.version()) {
                store.saveState(new InvariantStore.State(scopeKey, document.version(),
                        serialize(document), Instant.now(clock)));
            }
            return document;
        }
        try {
            requireSystemInvariantsIntact(previous, document, "файле при старте");
            requireVersionGrowth(previous, document, "файле при старте");
        } catch (InvariantException e) {
            // Файл изменили без роста версии или сломали system-правило:
            // применяем последний валидный snapshot.
            return previous;
        }
        List<InvariantChange> changes = new ArrayList<>();
        apply(scopeKey, sessionId, scope, previous, document, changes,
                Instant.now(clock));
        return document;
    }

    private void applyBaseline(String scopeKey, String scope, String sessionId,
                               InvariantDocument document) {
        if (store.state(scopeKey).isPresent()) {
            return;
        }
        Instant now = Instant.now(clock);
        store.saveState(new InvariantStore.State(scopeKey, document.version(),
                serialize(document), now));
        String reason = reasonOf(document);
        if (document.invariants().isEmpty()) {
            store.appendChange(InvariantChange.of(scope, sessionId, null,
                    InvariantChange.BASELINE, null, "[]", reason, now));
            return;
        }
        for (Invariant invariant : document.invariants()) {
            store.appendChange(InvariantChange.of(scope, sessionId, invariant.id(),
                    InvariantChange.BASELINE, null, serialize(invariant), reason, now));
        }
    }

    private InvariantDocument readPolicyFile(Path path, String label,
                                             InvariantDocument old) {
        Optional<InvariantDocument> file = readFile(path);
        if (file.isPresent()) {
            return file.get();
        }
        int nextVersion = Math.max(old.version(), 0) + 1;
        return InvariantDocument.empty(nextVersion,
                "Файл " + label + " не найден: инвариантов нет");
    }

    private Optional<InvariantDocument> readFile(Path path) {
        if (path == null || !Files.exists(path)) {
            return Optional.empty();
        }
        String text;
        try {
            text = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new InvariantException("Не удалось прочитать " + fileName(path) + ": "
                    + e.getMessage());
        }
        if (text.isBlank()) {
            return Optional.empty();
        }
        try {
            InvariantDocument document = JSON.readValue(text, InvariantDocument.class);
            validate(document, path);
            return Optional.of(document);
        } catch (JsonProcessingException e) {
            throw new InvariantException("Некорректный JSON в " + fileName(path) + ": "
                    + shorten(e.getOriginalMessage()));
        }
    }

    private void validate(InvariantDocument document, Path path) {
        String where = fileName(path);
        if (document == null) {
            throw invalid(where, "пустой документ");
        }
        if (document.version() == null || document.version() < 1) {
            throw invalid(where, "version должен быть целым числом не меньше 1");
        }
        if (document.changeReason() == null
                || document.changeReason().strip().length() < 3) {
            throw invalid(where, "changeReason обязателен (минимум 3 символа)");
        }
        if (document.updatedAt() != null && !document.updatedAt().isBlank()) {
            try {
                Instant.parse(document.updatedAt());
            } catch (RuntimeException e) {
                throw invalid(where, "updatedAt должен быть ISO-8601 instant");
            }
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Invariant invariant : document.invariants()) {
            if (invariant == null) {
                throw invalid(where, "элемент invariants пустой");
            }
            if (invariant.id() == null
                    || !invariant.id().matches("^[a-z0-9][a-z0-9._-]*$")) {
                throw invalid(where, "некорректный id правила: " + invariant.id());
            }
            if (!ids.add(invariant.id())) {
                throw invalid(where, "повторяющийся id правила: " + invariant.id());
            }
            if (!Invariant.SOURCE_SYSTEM.equals(invariant.source())
                    && !Invariant.SOURCE_USER.equals(invariant.source())) {
                throw invalid(where, "source правила " + invariant.id()
                        + " должен быть system или user");
            }
            if (invariant.title() == null || invariant.title().strip().length() < 3) {
                throw invalid(where, "title правила " + invariant.id()
                        + " должен быть не короче 3 символов");
            }
            if (invariant.category() == null
                    || !CATEGORIES.contains(invariant.category())) {
                throw invalid(where, "неизвестная category правила " + invariant.id()
                        + ": " + invariant.category());
            }
            if (invariant.rule() == null || invariant.rule().strip().length() < 3) {
                throw invalid(where, "rule правила " + invariant.id()
                        + " должен быть не короче 3 символов");
            }
            if (invariant.active() == null) {
                throw invalid(where, "active правила " + invariant.id() + " обязателен");
            }
            if (Invariant.FORBIDDEN_TERMS.equals(invariant.enforcement())) {
                if (invariant.terms().isEmpty()) {
                    throw invalid(where, "для FORBIDDEN_TERMS нужен непустой terms ("
                            + invariant.id() + ")");
                }
                validateTerms(invariant.terms(), "terms", invariant.id(), where);
            } else if (Invariant.MAX_AMOUNT.equals(invariant.enforcement())) {
                if (invariant.maxAmount() == null || invariant.maxAmount() <= 0) {
                    throw invalid(where, "для MAX_AMOUNT нужен положительный maxAmount ("
                            + invariant.id() + ")");
                }
                if (invariant.contextTerms().isEmpty()) {
                    throw invalid(where, "для MAX_AMOUNT нужен непустой contextTerms ("
                            + invariant.id() + ")");
                }
                validateTerms(invariant.contextTerms(), "contextTerms",
                        invariant.id(), where);
            } else {
                throw invalid(where, "неизвестный enforcement правила " + invariant.id()
                        + ": " + invariant.enforcement());
            }
        }
    }

    private void validateTerms(List<String> values, String field, String id, String where) {
        Set<String> seen = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw invalid(where, "пустой элемент " + field + " правила " + id);
            }
            if (!seen.add(value)) {
                throw invalid(where, "повторяющийся элемент " + field + " правила " + id);
            }
        }
    }

    private void requireSystemInvariantsIntact(InvariantDocument oldDocument,
                                               InvariantDocument newDocument,
                                               String where) {
        // Пустой файл или пустой invariants: [] — это явное состояние
        // «инвариантов нет», разрешённое README. Запрещено только тихо
        // удалять отдельные system-правила, оставляя остальные.
        if (newDocument.invariants().isEmpty()) {
            return;
        }
        Map<String, Invariant> newById = new LinkedHashMap<>();
        for (Invariant invariant : newDocument.invariants()) {
            newById.put(invariant.id(), invariant);
        }
        for (Invariant invariant : oldDocument.invariants()) {
            if (!Invariant.SOURCE_SYSTEM.equals(invariant.source())) {
                continue;
            }
            Invariant replacement = newById.get(invariant.id());
            if (replacement == null) {
                throw new InvariantException("Системный инвариант «"
                        + invariant.title() + "» (" + invariant.id()
                        + ") нельзя удалить из " + where
                        + ": отключите его через \"active\": false");
            }
            if (!Invariant.SOURCE_SYSTEM.equals(replacement.source())) {
                throw new InvariantException("Системный инвариант «"
                        + invariant.title() + "» (" + invariant.id()
                        + ") нельзя перевести в source=user");
            }
        }
    }

    private void requireVersionGrowth(InvariantDocument oldDocument,
                                      InvariantDocument newDocument,
                                      String where) {
        if (newDocument.version() < oldDocument.version()) {
            throw new InvariantException("Версия не может уменьшаться: в " + where
                    + " было " + oldDocument.version() + ", стало "
                    + newDocument.version() + ".");
        }
        boolean same = canonical(oldDocument.invariants())
                .equals(canonical(newDocument.invariants()));
        if (same) {
            return;
        }
        if (newDocument.version() <= oldDocument.version()) {
            throw new InvariantException("Содержимое изменилось, но версия не выросла: "
                    + "в " + where + " было " + oldDocument.version()
                    + ", стало " + newDocument.version()
                    + ". Увеличьте version перед перечитыванием.");
        }
    }

    private void apply(String scopeKey, String sessionId, String scope,
                       InvariantDocument oldDocument, InvariantDocument newDocument,
                       List<InvariantChange> changes, Instant now) {
        boolean same = canonical(oldDocument.invariants())
                .equals(canonical(newDocument.invariants()));
        if (same && oldDocument.version() == newDocument.version()) {
            return;
        }
        store.saveState(new InvariantStore.State(scopeKey, newDocument.version(),
                serialize(newDocument), now));
        if (same) {
            return;
        }
        List<InvariantChange> diff = diff(oldDocument, newDocument, scope, sessionId,
                reasonOf(newDocument), now);
        for (InvariantChange change : diff) {
            store.appendChange(change);
            changes.add(change);
        }
    }

    private List<InvariantChange> diff(InvariantDocument oldDocument,
                                       InvariantDocument newDocument,
                                       String scope, String sessionId,
                                       String reason, Instant now) {
        Map<String, Invariant> oldById = new LinkedHashMap<>();
        for (Invariant invariant : oldDocument.invariants()) {
            oldById.put(invariant.id(), invariant);
        }
        Map<String, Invariant> newById = new LinkedHashMap<>();
        for (Invariant invariant : newDocument.invariants()) {
            newById.put(invariant.id(), invariant);
        }
        List<InvariantChange> changes = new ArrayList<>();
        for (Invariant invariant : newDocument.invariants()) {
            Invariant previous = oldById.get(invariant.id());
            String newJson = serialize(invariant);
            if (previous == null) {
                changes.add(InvariantChange.of(scope, sessionId, invariant.id(),
                        InvariantChange.ADD, null, newJson, reason, now));
                continue;
            }
            String oldJson = serialize(previous);
            if (oldJson.equals(newJson)) {
                continue;
            }
            String action = Boolean.TRUE.equals(previous.active())
                    && !Boolean.TRUE.equals(invariant.active())
                    ? InvariantChange.DISABLE : InvariantChange.CHANGE;
            changes.add(InvariantChange.of(scope, sessionId, invariant.id(),
                    action, oldJson, newJson, reason, now));
        }
        for (Invariant invariant : oldDocument.invariants()) {
            if (!newById.containsKey(invariant.id())) {
                changes.add(InvariantChange.of(scope, sessionId, invariant.id(),
                        InvariantChange.REMOVE, serialize(invariant), null, reason, now));
            }
        }
        return changes;
    }

    private Optional<InvariantDocument> parseState(InvariantStore.State state) {
        try {
            InvariantDocument document = JSON.readValue(state.json(), InvariantDocument.class);
            validate(document, Path.of("invariant_state/" + state.scopeKey()));
            return Optional.of(document);
        } catch (JsonProcessingException | InvariantException e) {
            return Optional.empty();
        }
    }

    private ScopeView scopeView(InvariantDocument document) {
        int active = 0;
        for (Invariant invariant : document.invariants()) {
            if (Boolean.TRUE.equals(invariant.active())) {
                active++;
            }
        }
        return new ScopeView(document.version(), document.invariants().size(), active,
                document.invariants());
    }

    private static void appendActive(List<ActiveInvariant> target,
                                     InvariantDocument document, String scope) {
        for (Invariant invariant : document.invariants()) {
            if (Boolean.TRUE.equals(invariant.active())) {
                target.add(new ActiveInvariant(invariant, scope));
            }
        }
    }

    private String canonical(List<Invariant> invariants) {
        try {
            return JSON.writeValueAsString(invariants);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Не удалось сравнить инварианты", e);
        }
    }

    private String serialize(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Не удалось сериализовать инварианты", e);
        }
    }

    private static String reasonOf(InvariantDocument document) {
        String reason = document.changeReason() == null
                ? "" : document.changeReason().strip();
        return reason.isBlank() ? InvariantDocument.EMPTY_REASON : reason;
    }

    private Path sessionPath(String sessionId) {
        return sessionsDir.resolve(requireSessionId(sessionId) + ".json");
    }

    private static String sessionScopeKey(String sessionId) {
        return "session:" + sessionId;
    }

    private static String blankToNull(String value) {
        if (value == null || value.strip().isBlank()) {
            return null;
        }
        return value.strip();
    }

    private static String requireSessionId(String sessionId) {
        String sid = blankToNull(sessionId);
        if (sid == null || !sid.matches("[A-Za-z0-9_-]{1,100}")) {
            throw new InvariantException("Некорректный идентификатор чата: " + sessionId);
        }
        return sid;
    }

    private static String fileName(Path path) {
        return path == null ? "файл" : path.getFileName().toString();
    }

    private static String shorten(String value) {
        if (value == null) {
            return "";
        }
        String text = value.replaceAll("\\s+", " ").strip();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    private static InvariantException invalid(String file, String detail) {
        return new InvariantException("Некорректный файл " + file + ": " + detail);
    }

    // --------------------------------------------------------------- типы

    public record ScopeView(int version, int count, int activeCount,
                            List<Invariant> invariants) {
    }

    public record View(ScopeView global, ScopeView session, int blocked) {
    }

    public record ActiveInvariant(Invariant invariant, String scope) {
    }

    public record ReloadResult(InvariantDocument global, InvariantDocument session,
                               List<InvariantChange> changes, Instant appliedAt) {
    }

    public static final class InvariantException extends RuntimeException {
        public InvariantException(String message) {
            super(message);
        }
    }
}
