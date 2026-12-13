package dev.voicewarden.core.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public final class MigrationContext {

    private final YamlOutline outline;
    private Map<?, ?> parsedTree;
    private final int indentStep;
    private final Set<String> touchedPaths = new LinkedHashSet<>();
    private final List<String> notes = new ArrayList<>();
    private String failureReason;
    private boolean modified;

    MigrationContext(YamlOutline outline, Map<?, ?> parsedTree, int indentStep) {
        this.outline = Objects.requireNonNull(outline, "outline");
        this.parsedTree = Objects.requireNonNull(parsedTree, "parsedTree");
        this.indentStep = Math.max(1, indentStep);
    }

    void refreshParsedTree(Map<?, ?> tree) {
        this.parsedTree = Objects.requireNonNull(tree, "tree");
    }

    public boolean has(String path) {
        return findEntry(path).isPresent();
    }

    public Optional<Object> value(String path) {
        Objects.requireNonNull(path, "path");
        Object current = parsedTree;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return Optional.empty();
            }
            Object found = null;
            boolean present = false;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (String.valueOf(entry.getKey()).equals(part)) {
                    found = entry.getValue();
                    present = true;
                    break;
                }
            }
            if (!present) {
                return Optional.empty();
            }
            current = found;
        }
        return Optional.ofNullable(current);
    }

    public Optional<String> stringValue(String path) {
        return value(path).map(raw -> {
            if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
                return null;
            }
            return String.valueOf(raw).strip();
        });
    }

    public boolean set(String path, String yamlValue) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(yamlValue, "yamlValue");
        String[] parts = path.split("\\.");
        Optional<YamlOutline.Entry> existing = findEntry(path);
        if (existing.isPresent()) {
            YamlOutline.Entry entry = existing.get();
            if (entry.isInserted()) {
                return false;
            }
            entry.body.clear();
            entry.children.clear();
            entry.replaceInlineValue(yamlValue);
            markTouched(path);
            return true;
        }
        ParentLocation parent = ensureParent(parts, parts.length - 1);
        if (parent == null) {
            return false;
        }
        String key = parts[parts.length - 1];
        String line = " ".repeat(parent.childIndent) + key + ": " + yamlValue;
        parent.entries.add(YamlOutline.Entry.created(key, parent.childIndent, line));
        markTouched(path);
        return true;
    }

    public boolean remove(String path) {
        Objects.requireNonNull(path, "path");
        String[] parts = path.split("\\.");
        Optional<ParentList> list = findParentList(parts);
        if (list.isEmpty()) {
            return false;
        }
        int index = indexOf(list.get().entries, parts[parts.length - 1]);
        if (index < 0) {
            return false;
        }
        removeEntryAt(list.get().entries, index, parts.length == 1);
        markTouched(path);
        return true;
    }

    public boolean insertBlock(String parentPath, String key, List<String> relativeLines) {
        Objects.requireNonNull(parentPath, "parentPath");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(relativeLines, "relativeLines");
        String fullPath = parentPath.isEmpty() ? key : parentPath + "." + key;
        if (has(fullPath)) {
            return false;
        }
        String[] parts = fullPath.split("\\.");
        ParentLocation parent = ensureParent(parts, parts.length - 1);
        if (parent == null) {
            return false;
        }
        List<String> indented = new ArrayList<>(relativeLines.size());
        String pad = " ".repeat(parent.childIndent);
        for (String line : relativeLines) {
            indented.add(line.isBlank() ? "" : pad + scaleRelativeIndent(line));
        }
        parent.entries.add(YamlOutline.Entry.inserted(key, parent.childIndent, indented));
        markTouched(fullPath);
        if (!parentPath.isEmpty()) {
            markTouched(parentPath);
        }
        return true;
    }

    public void note(String message) {
        if (message != null && !message.isBlank()) {
            notes.add(message.strip());
        }
    }

    public void fail(String reason) {
        if (reason != null && !reason.isBlank()) {
            this.failureReason = reason.strip();
        }
    }

    Optional<String> failureReason() {
        return Optional.ofNullable(failureReason);
    }

    boolean isModified() {
        return modified;
    }

    Set<String> touchedPaths() {
        return Set.copyOf(touchedPaths);
    }

    List<String> notes() {
        return List.copyOf(notes);
    }

    private void markTouched(String path) {
        modified = true;
        touchedPaths.add(path);
    }

    private Optional<YamlOutline.Entry> findEntry(String path) {
        String[] parts = path.split("\\.");
        List<YamlOutline.Entry> current = outline.entries;
        YamlOutline.Entry found = null;
        for (String part : parts) {
            int idx = indexOf(current, part);
            if (idx < 0) {
                return Optional.empty();
            }
            found = current.get(idx);
            current = found.children;
        }
        return Optional.ofNullable(found);
    }

    private Optional<ParentList> findParentList(String[] parts) {
        if (parts.length == 0) {
            return Optional.empty();
        }
        List<YamlOutline.Entry> current = outline.entries;
        for (int i = 0; i < parts.length - 1; i++) {
            int idx = indexOf(current, parts[i]);
            if (idx < 0) {
                return Optional.empty();
            }
            current = current.get(idx).children;
        }
        return Optional.of(new ParentList(current));
    }

    private ParentLocation ensureParent(String[] parts, int depth) {
        List<YamlOutline.Entry> current = outline.entries;
        int currentIndent = current.isEmpty() ? 0 : current.get(0).indent;
        for (int i = 0; i < depth; i++) {
            String key = parts[i];
            int idx = indexOf(current, key);
            YamlOutline.Entry entry;
            if (idx < 0) {
                entry = YamlOutline.Entry.created(key, currentIndent, " ".repeat(currentIndent) + key + ":");
                current.add(entry);
            } else {
                entry = current.get(idx);
                if (entry.isInserted()) {
                    return null;
                }
                if (entry.children.isEmpty() && !entry.inlineValue().isEmpty()) {
                    String inline = entry.inlineValue();
                    if (!inline.equals("{}") && !inline.equals("null") && !inline.equals("~")) {
                        return null;
                    }
                    entry.replaceInlineValue("");
                    entry.body.clear();
                }
            }
            current = entry.children;
            currentIndent = current.isEmpty() ? entry.indent + indentStep : current.get(0).indent;
        }
        return new ParentLocation(current, currentIndent);
    }

    private static YamlOutline.Entry removeEntryAt(List<YamlOutline.Entry> entries, int index, boolean root) {
        YamlOutline.Entry removed = entries.remove(index);
        if (root && index == 0 && !entries.isEmpty() && !removed.leading.isEmpty()) {
            int lastBlank = -1;
            for (int i = 0; i < removed.leading.size(); i++) {
                if (removed.leading.get(i).isBlank()) {
                    lastBlank = i;
                }
            }
            if (lastBlank >= 0) {
                List<String> header = new ArrayList<>(removed.leading.subList(0, lastBlank + 1));
                entries.get(0).leading.addAll(0, header);
            }
        }
        return removed;
    }

    private String scaleRelativeIndent(String line) {
        int leading = YamlOutline.indentOf(line);
        if (leading == 0 || indentStep == 2) {
            return line;
        }
        int scaled = leading % 2 == 0 ? leading / 2 * indentStep : leading;
        return " ".repeat(scaled) + line.substring(leading);
    }

    private static int indexOf(List<YamlOutline.Entry> entries, String key) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key.equals(key)) {
                return i;
            }
        }
        return -1;
    }

    private record ParentList(List<YamlOutline.Entry> entries) {
    }

    private record ParentLocation(List<YamlOutline.Entry> entries, int childIndent) {
    }
}
