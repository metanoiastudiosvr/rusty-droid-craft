package dev.horizon.android;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Pluggable per-version native engine module loader for Rusty Droid Craft (26.3 -> 26.4.1 -> future).
 *
 * Reads {@code files/selected-engine.txt}:
 *   Line 1: resolved Minecraft version id (e.g. {@code 26.4.1}, {@code 27.0})
 *   Line 2: optional relative path inside {@code files/engines/} (e.g. {@code 27.0/libhorizon_android.so}),
 *           or empty to run the bundled APK engine ({@code 26.4.1}).
 *
 * Includes canonical path validation, ELF header verification, and a 2-try crash fallback back to
 * the bundled native engine.
 */
final class EngineModules {
    private EngineModules() {}

    static final String LIBRARY = "libhorizon_android.so";
    private static final String SELECTED_FILE = "selected-engine.txt";
    private static final int TRIES = 2;

    private static File enginesDir(Context context) {
        return new File(context.getFilesDir(), "engines");
    }

    private static File selectedFile(Context context) {
        return new File(context.getFilesDir(), SELECTED_FILE);
    }

    static String selectedVersion(Context context) {
        String[] lines = readSelectionLines(context);
        if (lines == null || lines.length == 0) {
            return null;
        }
        String version = lines[0].trim();
        return isSafeVersion(version) ? version : null;
    }

    /**
     * Resolves a verified external per-version engine library under {@code files/engines/},
     * or returns null when the bundled APK engine ({@code 26.4.1}) should be used.
     */
    static File chosen(Context context) {
        String[] lines = readSelectionLines(context);
        if (lines == null || lines.length < 2) {
            return null;
        }
        String version = lines[0].trim();
        String relPath = lines[1].trim();
        if (!isSafeVersion(version) || relPath.isEmpty() || relPath.startsWith("/") || relPath.contains("..")) {
            return null;
        }
        File root = enginesDir(context);
        File candidate = new File(root, relPath);
        try {
            File canonicalRoot = root.getCanonicalFile();
            File canonicalLib = candidate.getCanonicalFile();
            String rootPrefix = canonicalRoot.getPath() + File.separator;
            if (!canonicalLib.getPath().startsWith(rootPrefix)
                    || !canonicalLib.isFile()
                    || !LIBRARY.equals(canonicalLib.getName())
                    || !hasElfHeader(canonicalLib)) {
                return null;
            }
            File starts = new File(root, "starts");
            int count = 0;
            try {
                String raw = read(starts);
                if (raw != null && !raw.isEmpty()) {
                    count = Integer.parseInt(raw);
                }
            } catch (NumberFormatException ignored) {
                count = 0;
            }
            if (count >= TRIES) {
                setAside(context, version,
                        "The Minecraft " + version + " native engine module stopped twice before "
                                + "presenting a frame, so Rusty Droid Craft fell back to the "
                                + "bundled 26.4.1 engine.");
                return null;
            }
            write(starts, Integer.toString(count + 1));
            return canonicalLib;
        } catch (IOException e) {
            return null;
        }
    }

    static void started(Context context) {
        new File(enginesDir(context), "starts").delete();
    }

    private static void setAside(Context context, String version, String notice) {
        File root = enginesDir(context);
        new File(root, "starts").delete();
        if (version != null && isSafeVersion(version)) {
            write(selectedFile(context), version + "\n\n");
        } else {
            selectedFile(context).delete();
        }
        write(new File(root, "notice"), notice);
    }

    private static String[] readSelectionLines(Context context) {
        String raw = read(selectedFile(context));
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.split("\\r?\\n", -1);
    }

    private static boolean isSafeVersion(String version) {
        if (version == null || version.isEmpty() || version.startsWith(".") || version.contains("..")) {
            return false;
        }
        for (int i = 0; i < version.length(); i++) {
            char c = version.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasElfHeader(File file) {
        byte[] magic = new byte[4];
        try (FileInputStream in = new FileInputStream(file)) {
            int n = in.read(magic);
            return n == 4 && magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F';
        } catch (IOException e) {
            return false;
        }
    }

    private static String read(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void write(File file, String text) {
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Best effort.
        }
    }
}
