package com.termux.terminal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parses and matches `key-remap` entries of the form
 * {@code ctrl+backspace=alt+backspace} one per line or comma-separated.
 * Modifiers are {@code ctrl}, {@code alt} and {@code shift}; targets are named
 * keys or terminal actions.
 */
public final class TerminalKeyRemap {

    public static final String DISABLED_VALUE = "disabled";
    public static final int MAX_MAPPINGS = 64;
    public static final int MODIFIER_MASK =
        TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_CTRL | TerminalKeyEvent.MOD_ALT;

    public enum Action {
        COPY,
        PASTE
    }

    public static final class Mapping {
        public final TerminalKeyEvent.Key sourceKey;
        public final int sourceMods;
        public final TerminalKeyEvent.Key targetKey;
        public final int targetMods;
        public final Action action;

        private Mapping(TerminalKeyEvent.Key sourceKey, int sourceMods,
                        TerminalKeyEvent.Key targetKey, int targetMods, Action action) {
            this.sourceKey = sourceKey;
            this.sourceMods = sourceMods;
            this.targetKey = targetKey;
            this.targetMods = targetMods;
            this.action = action;
        }

        public boolean isAction() {
            return action != null;
        }

        public boolean matches(TerminalKeyEvent.Key key, int mods) {
            return sourceKey == key && sourceMods == (mods & MODIFIER_MASK);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Mapping)) return false;
            Mapping mapping = (Mapping) other;
            return sourceKey == mapping.sourceKey && sourceMods == mapping.sourceMods
                && targetKey == mapping.targetKey && targetMods == mapping.targetMods
                && action == mapping.action;
        }

        @Override
        public int hashCode() {
            int result = sourceKey.hashCode();
            result = 31 * result + sourceMods;
            result = 31 * result + (targetKey == null ? 0 : targetKey.hashCode());
            result = 31 * result + targetMods;
            result = 31 * result + (action == null ? 0 : action.hashCode());
            return result;
        }
    }

    private static final Map<String, Integer> MODIFIERS = buildModifiers();
    private static final Map<String, TerminalKeyEvent.Key> KEYS = buildKeys();
    private static final Map<String, Action> ACTIONS = buildActions();

    private TerminalKeyRemap() {}

    public static boolean isDisabled(String value) {
        if (value == null) return true;
        String trimmed = value.trim();
        return trimmed.isEmpty() || DISABLED_VALUE.equalsIgnoreCase(trimmed);
    }

    public static Mapping find(List<Mapping> mappings, TerminalKeyEvent.Key sourceKey, int sourceMods) {
        if (mappings == null || mappings.isEmpty() || sourceKey == null) return null;
        int normalized = sourceMods & MODIFIER_MASK;
        for (Mapping mapping : mappings) {
            if (mapping.matches(sourceKey, normalized)) return mapping;
        }
        return null;
    }

    /**
     * Parses newline-separated or comma-separated {@code source=target} mappings.
     *
     * @param value literal property value, or null
     * @return immutable mappings, empty when absent or disabled
     * @throws IllegalArgumentException when the syntax, modifier, key or action is invalid
     */
    public static List<Mapping> parse(String value) {
        if (isDisabled(value)) return Collections.emptyList();
        String[] entries = value.split("(?:\\r?\\n|,)", -1);
        if (entries.length > MAX_MAPPINGS) {
            throw new IllegalArgumentException("at most " + MAX_MAPPINGS + " mappings are allowed");
        }
        List<Mapping> mappings = new ArrayList<>(entries.length);
        Set<String> sources = new HashSet<>();
        for (int i = 0; i < entries.length; i++) {
            String entry = entries[i].trim();
            if (entry.isEmpty()) {
                throw new IllegalArgumentException("empty mapping at position " + (i + 1));
            }
            Mapping mapping = parseMapping(entry);
            String source = mapping.sourceKey + ":" + mapping.sourceMods;
            if (!sources.add(source)) {
                throw new IllegalArgumentException("duplicate source in \"" + entry + "\"");
            }
            mappings.add(mapping);
        }
        return Collections.unmodifiableList(mappings);
    }

    private static Mapping parseMapping(String entry) {
        int separator = entry.indexOf('=');
        if (separator <= 0 || separator == entry.length() - 1 || entry.indexOf('=', separator + 1) >= 0) {
            throw new IllegalArgumentException("\"" + entry + "\" must be source=target");
        }
        String sourceText = entry.substring(0, separator).trim();
        String targetText = entry.substring(separator + 1).trim();

        ParsedSource source = parseSource(sourceText);
        String target = targetText.toLowerCase(Locale.ROOT);
        Action action = ACTIONS.get(target);
        if (action != null) {
            return new Mapping(source.key, source.mods, null, 0, action);
        }
        ParsedTarget keyTarget = parseTarget(targetText);
        return new Mapping(source.key, source.mods, keyTarget.key, keyTarget.mods, null);
    }

    private static ParsedSource parseSource(String text) {
        String[] parts = split(text);
        int mods = 0;
        for (int i = 0; i < parts.length - 1; i++) {
            String token = parts[i];
            Integer mod = MODIFIERS.get(token);
            if (mod == null) {
                throw new IllegalArgumentException("unknown modifier \"" + token + "\" in \"" + text + "\"");
            }
            if ((mods & mod) != 0) {
                throw new IllegalArgumentException("duplicate modifier \"" + token + "\" in \"" + text + "\"");
            }
            mods |= mod;
        }
        String keyToken = parts[parts.length - 1];
        TerminalKeyEvent.Key key = KEYS.get(keyToken);
        if (key == null) {
            throw new IllegalArgumentException("unknown source key \"" + keyToken + "\"");
        }
        return new ParsedSource(key, mods);
    }

    private static ParsedTarget parseTarget(String text) {
        String[] parts = split(text);
        int mods = 0;
        for (int i = 0; i < parts.length - 1; i++) {
            String token = parts[i];
            Integer mod = MODIFIERS.get(token);
            if (mod == null) {
                throw new IllegalArgumentException("unknown modifier \"" + token + "\" in \"" + text + "\"");
            }
            if ((mods & mod) != 0) {
                throw new IllegalArgumentException("duplicate modifier \"" + token + "\" in \"" + text + "\"");
            }
            mods |= mod;
        }
        String keyToken = parts[parts.length - 1];
        if (ACTIONS.containsKey(keyToken)) {
            throw new IllegalArgumentException("action \"" + keyToken + "\" cannot have modifiers");
        }
        TerminalKeyEvent.Key key = KEYS.get(keyToken);
        if (key == null) {
            throw new IllegalArgumentException("unknown target key or action \"" + keyToken + "\"");
        }
        // Shifted digits depend on the active keyboard layout, which the backend-neutral parser
        // cannot resolve consistently.
        if ((mods & TerminalKeyEvent.MOD_SHIFT) != 0 && key.name().startsWith("DIGIT_")) {
            throw new IllegalArgumentException("shift+digit target \"" + keyToken + "\" is not supported");
        }
        return new ParsedTarget(key, mods);
    }

    private static String[] split(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("empty expression");
        }
        String[] raw = text.split("\\+", -1);
        String[] parts = new String[raw.length];
        for (int i = 0; i < raw.length; i++) {
            String part = raw[i].toLowerCase(Locale.ROOT);
            if (part.isEmpty()) {
                throw new IllegalArgumentException("empty token in \"" + text + "\"");
            }
            if (!part.equals(part.trim())) {
                throw new IllegalArgumentException("whitespace around '+' is not allowed in \"" + text + "\"");
            }
            parts[i] = part;
        }
        return parts;
    }

    private static final class ParsedSource {
        final TerminalKeyEvent.Key key;
        final int mods;

        ParsedSource(TerminalKeyEvent.Key key, int mods) {
            this.key = key;
            this.mods = mods;
        }
    }

    private static final class ParsedTarget {
        final TerminalKeyEvent.Key key;
        final int mods;

        ParsedTarget(TerminalKeyEvent.Key key, int mods) {
            this.key = key;
            this.mods = mods;
        }
    }

    private static Map<String, Integer> buildModifiers() {
        Map<String, Integer> modifiers = new HashMap<>();
        modifiers.put("ctrl", TerminalKeyEvent.MOD_CTRL);
        modifiers.put("alt", TerminalKeyEvent.MOD_ALT);
        modifiers.put("shift", TerminalKeyEvent.MOD_SHIFT);
        return modifiers;
    }

    private static Map<String, TerminalKeyEvent.Key> buildKeys() {
        Map<String, TerminalKeyEvent.Key> keys = new HashMap<>();
        for (int i = 0; i < 26; i++) {
            keys.put(String.valueOf((char) ('a' + i)),
                TerminalKeyEvent.Key.valueOf(String.valueOf((char) ('A' + i))));
        }
        for (int i = 0; i < 10; i++) {
            keys.put(String.valueOf((char) ('0' + i)),
                TerminalKeyEvent.Key.valueOf("DIGIT_" + i));
        }
        keys.put("backspace", TerminalKeyEvent.Key.BACKSPACE);
        keys.put("delete", TerminalKeyEvent.Key.DELETE);
        keys.put("del", TerminalKeyEvent.Key.DELETE);
        keys.put("insert", TerminalKeyEvent.Key.INSERT);
        keys.put("ins", TerminalKeyEvent.Key.INSERT);
        keys.put("escape", TerminalKeyEvent.Key.ESCAPE);
        keys.put("esc", TerminalKeyEvent.Key.ESCAPE);
        keys.put("enter", TerminalKeyEvent.Key.ENTER);
        keys.put("return", TerminalKeyEvent.Key.ENTER);
        keys.put("tab", TerminalKeyEvent.Key.TAB);
        keys.put("space", TerminalKeyEvent.Key.SPACE);
        keys.put("home", TerminalKeyEvent.Key.HOME);
        keys.put("end", TerminalKeyEvent.Key.END);
        keys.put("page-up", TerminalKeyEvent.Key.PAGE_UP);
        keys.put("pageup", TerminalKeyEvent.Key.PAGE_UP);
        keys.put("page-down", TerminalKeyEvent.Key.PAGE_DOWN);
        keys.put("pagedown", TerminalKeyEvent.Key.PAGE_DOWN);
        keys.put("up", TerminalKeyEvent.Key.ARROW_UP);
        keys.put("arrow-up", TerminalKeyEvent.Key.ARROW_UP);
        keys.put("down", TerminalKeyEvent.Key.ARROW_DOWN);
        keys.put("arrow-down", TerminalKeyEvent.Key.ARROW_DOWN);
        keys.put("left", TerminalKeyEvent.Key.ARROW_LEFT);
        keys.put("arrow-left", TerminalKeyEvent.Key.ARROW_LEFT);
        keys.put("right", TerminalKeyEvent.Key.ARROW_RIGHT);
        keys.put("arrow-right", TerminalKeyEvent.Key.ARROW_RIGHT);
        for (int i = 1; i <= 12; i++) {
            keys.put("f" + i, TerminalKeyEvent.Key.valueOf("F" + i));
        }
        return keys;
    }

    private static Map<String, Action> buildActions() {
        Map<String, Action> actions = new HashMap<>();
        actions.put("copy", Action.COPY);
        actions.put("paste", Action.PASTE);
        return actions;
    }

}
