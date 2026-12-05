package com.dsh.vivo2google;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Run log, kept in memory and mirrored to a file so it survives the process.
 *
 * The point is reportability: when a conversion fails, the reason belongs in text the user
 * can copy out or attach, not in a screenshot of one row. The file lives in the app's own
 * external directory, which needs no permission and is reachable from a file manager.
 */
final class Logger {

    private static final int LIMIT = 400;
    private static final List<String> LINES = new ArrayList<>();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static File file;

    private Logger() {
    }

    static synchronized void init(File directory) {
        if (directory == null) return;
        file = new File(directory, "vivo2google.log");
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            List<String> all = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) all.add(line);
            LINES.clear();
            for (int i = Math.max(0, all.size() - LIMIT); i < all.size(); i++) {
                LINES.add(all.get(i));
            }
        } catch (IOException ignored) {
            // first run, or the directory was cleaned
        }
    }

    static synchronized void log(String message) {
        String line = TIME.format(new Date()) + "  " + message;
        LINES.add(line);
        while (LINES.size() > LIMIT) LINES.remove(0);
        if (file != null) {
            try (Writer writer = new FileWriter(file, true)) {
                writer.write(line + "\n");
            } catch (IOException ignored) {
            }
        }
    }

    static synchronized String text() {
        return String.join("\n", LINES);
    }

    static synchronized void clear() {
        LINES.clear();
        if (file != null) {
            try (Writer writer = new FileWriter(file)) {
                writer.write("");
            } catch (IOException ignored) {
            }
        }
    }

    static synchronized String filePath() {
        return file == null ? "" : file.getAbsolutePath();
    }
}
