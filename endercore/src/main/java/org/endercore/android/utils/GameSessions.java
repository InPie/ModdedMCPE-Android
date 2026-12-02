package org.endercore.android.utils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// A file per game process. The process writes who it is when a launch starts, appends its crash reports
// below and deletes the file when the game closes normally. The launcher reads what is left once the
// process is gone.
public final class GameSessions {
    private static final String EXTENSION = ".txt";
    private static final String KEY_PID = "pid";
    private static final String KEY_PROCESS = "process";
    private static final String KEY_INSTANCE = "instance";
    private static final String KEY_GAME_VERSION = "game_version";
    private static final String KEY_STARTED = "started";
    private static final char KEY_SEPARATOR = '=';
    private static final char LINE_END = '\n';
    // An empty line ends the header, the reports follow it
    private static final String HEADER_END = "\n\n";

    private final File dir;

    public GameSessions(File dir) {
        this.dir = dir;
    }

    public File start(int pid, String processName, String instanceId, String gameVersion) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Failed to create " + dir.getAbsolutePath());
        }
        StringBuilder header = new StringBuilder();
        appendLine(header, KEY_PID, pid);
        appendLine(header, KEY_PROCESS, processName);
        appendLine(header, KEY_INSTANCE, instanceId);
        appendLine(header, KEY_GAME_VERSION, gameVersion);
        appendLine(header, KEY_STARTED, System.currentTimeMillis());
        header.append(LINE_END);
        // The launcher never sees a file without its header. A file of an earlier process with the same pid is replaced.
        File file = new File(dir, pid + EXTENSION);
        FileUtils.writeAtomic(file, header.toString());
        return file;
    }

    // For a process that the launcher ends itself
    public void close(int pid) {
        new File(dir, pid + EXTENSION).delete();
    }

    // A session that has been closed takes no reports
    public static void appendReport(File file, String report) throws IOException {
        if (!file.exists()) {
            return;
        }
        try (FileOutputStream output = new FileOutputStream(file, true)) {
            output.write(report.getBytes(StandardCharsets.UTF_8));
        }
    }

    public List<Session> list() {
        List<Session> sessions = new ArrayList<>();
        File[] files = dir.listFiles((parent, name) -> name.endsWith(EXTENSION));
        if (files == null) {
            return sessions;
        }
        for (File file : files) {
            try {
                sessions.add(read(file));
            } catch (IOException ignored) {
                // Closed after the listing
            }
        }
        return sessions;
    }

    public static Session read(File file) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        FileUtils.copy(file, bytes);
        String content = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        int headerEnd = content.indexOf(HEADER_END);
        String header = headerEnd < 0 ? content : content.substring(0, headerEnd);
        String report = headerEnd < 0 ? "" : content.substring(headerEnd + HEADER_END.length()).trim();
        Map<String, String> values = new HashMap<>();
        for (String line : header.split(String.valueOf(LINE_END))) {
            int separator = line.indexOf(KEY_SEPARATOR);
            if (separator > 0) {
                values.put(line.substring(0, separator), line.substring(separator + 1));
            }
        }
        try {
            return new Session(file, Integer.parseInt(values.get(KEY_PID)), values.get(KEY_PROCESS),
                    values.get(KEY_INSTANCE), values.get(KEY_GAME_VERSION), Long.parseLong(values.get(KEY_STARTED)), report);
        } catch (NumberFormatException e) {
            throw new IOException("Not a game session: " + file.getAbsolutePath(), e);
        }
    }

    private static void appendLine(StringBuilder header, String key, Object value) {
        header.append(key).append(KEY_SEPARATOR).append(value).append(LINE_END);
    }

    public static final class Session {
        public final File file;
        public final int pid;
        public final String processName;
        public final String instanceId;
        public final String gameVersion;
        public final long started;
        // Crash reports the process wrote, empty when there are none
        public final String report;

        Session(File file, int pid, String processName, String instanceId, String gameVersion, long started,
                String report) {
            this.file = file;
            this.pid = pid;
            this.processName = processName;
            this.instanceId = instanceId;
            this.gameVersion = gameVersion;
            this.started = started;
            this.report = report;
        }
    }
}
