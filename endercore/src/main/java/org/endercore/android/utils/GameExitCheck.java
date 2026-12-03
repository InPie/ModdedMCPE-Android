package org.endercore.android.utils;

import android.annotation.TargetApi;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import org.endercore.android.interf.IFileEnvironment;
import org.endercore.android.operator.instance.InstanceStorage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

// Runs in the launcher process. Goes through the game processes that ended without closing their session
// and finds the exit the player should hear about. Android 11+ records why a process ended. Before that
// only what the game process wrote into its session is known.
public final class GameExitCheck {
    public static final int KIND_NONE = 0;
    public static final int KIND_CRASH = 1;
    public static final int KIND_FREEZE = 2;
    // The game disappeared from the screen without a report
    public static final int KIND_CLOSED = 3;

    private static final String TAG = "EnderCore-GameExitCheck";
    // The launcher screen can open while the system still takes a dump of the crashed process
    private static final long PROCESS_END_WAIT_MS = 20_000;
    private static final long PROCESS_END_POLL_MS = 500;
    // The exit record, and for a native crash the tombstone, come shortly after the end of the process
    private static final long RECORD_WAIT_MS = 1000;
    private static final int RECORD_ATTEMPTS = 4;
    private static final int MAX_TRACE_BYTES = 8 << 20;
    private static final int SIGKILL = 9;
    // Modification times of the game's files are compared with the start of the run
    private static final long CLOCK_SLACK_MS = 2000;
    // ApplicationExitInfo.REASON_* by value
    private static final String[] REASON_NAMES = {
            "UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR",
            "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE", "USER_REQUESTED",
            "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER", "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED"
    };
    // for Android 17+: a process over its memory limit ends with REASON_OTHER and this in the description
    private static final String MEMORY_LIMITER = "MemoryLimiter";
    private static final String ANR_SUBJECT = "Subject:";
    private static final String ANR_MAIN_THREAD = "\n\"main\" ";

    private static final String FILE_SESSION = "session.txt";
    private static final String FILE_TOMBSTONE = "tombstone.pb";
    private static final String FILE_ANR = "anr.txt";
    private static final String EXTENSION_MINIDUMP = ".dmp";
    // for 1.17+
    private static final String EXTENSION_CRASHED_SESSION = ".crashedsession";

    private GameExitCheck() {
    }

    public static final class Result {
        public final int kind;
        // What the game lacked, null when nothing points to that
        public final Shortage shortage;
        public final String instanceId;
        // Text for the error screen and the folder with the report, both null for KIND_CLOSED
        public final String details;
        public final File reportDir;

        Result(int kind, Shortage shortage, String instanceId, String details, File reportDir) {
            this.kind = kind;
            this.shortage = shortage;
            this.instanceId = instanceId;
            this.details = details;
            this.reportDir = reportDir;
        }
    }

    // What the system recorded about the end of a process, with the tombstone or the ANR trace
    private static final class ExitRecord {
        final int reason;
        final int status;
        final String description;
        final byte[] trace;

        ExitRecord(int reason, int status, String description, byte[] trace) {
            this.reason = reason;
            this.status = status;
            this.description = description;
            this.trace = trace;
        }
    }

    // Returns the latest exit to show, null when there is none. Waits for the game process to end and for the
    // records of the system, so it runs off the main thread.
    public static Result check(Context context, IFileEnvironment fileEnvironment) {
        List<GameSessions.Session> ended = waitForEnd(context, new GameSessions(new File(fileEnvironment.getGameSessionsDirPath())));
        if (!ended.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            SystemClock.sleep(RECORD_WAIT_MS);
        }
        Result latest = null;
        long latestStart = Long.MIN_VALUE;
        for (GameSessions.Session session : ended) {
            Result result = inspect(context, fileEnvironment, session);
            if (!session.file.delete()) {
                Log.w(TAG, "Failed to delete " + session.file);
            }
            if (result != null && session.started > latestStart) {
                latest = result;
                latestStart = session.started;
            }
        }
        return latest;
    }

    // Crash dumps that the game itself wrote during the run of a report
    public static List<File> gameDumps(File reportDir, IFileEnvironment fileEnvironment) {
        List<File> dumps = new ArrayList<>();
        try {
            GameSessions.Session session = GameSessions.read(new File(reportDir, FILE_SESSION));
            File instanceDir = new File(fileEnvironment.getInstanceDirPath(session.instanceId));
            collectDumps(new InstanceStorage(instanceDir).getDataDir(), session.started - CLOCK_SLACK_MS, dumps);
        } catch (IOException e) {
            Log.w(TAG, "Failed to read the session in " + reportDir, e);
        }
        return dumps;
    }

    // The folder of the dumps depends on the version: files in 1.0 - 1.5, files/minidumps in 1.16, crash in 1.26
    private static void collectDumps(File dir, long modifiedSince, List<File> dumps) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                collectDumps(file, modifiedSince, dumps);
            } else if (file.lastModified() >= modifiedSince
                    && (file.getName().endsWith(EXTENSION_MINIDUMP) || file.getName().endsWith(EXTENSION_CRASHED_SESSION))) {
                dumps.add(file);
            }
        }
    }

    // What the player is told about an exit the system recorded. A game that wrote a crash report (hasReport) has
    // crashed, even if the player closed it first: it doesn't respond while the system takes a dump.
    static int kindOf(int reason, int status, boolean onScreen, boolean hasReport) {
        if (hasReport) {
            return KIND_CRASH;
        }
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH:
            case ApplicationExitInfo.REASON_CRASH_NATIVE:
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE:
                return KIND_CRASH;
            case ApplicationExitInfo.REASON_ANR:
                return KIND_FREEZE;
            case ApplicationExitInfo.REASON_SIGNALED:
                return status == SIGKILL ? closedKind(onScreen) : KIND_CRASH;
            case ApplicationExitInfo.REASON_EXIT_SELF:
                return status == 0 ? KIND_NONE : KIND_CRASH;
            // The player closed the game, updated the launcher or changed its settings in the system
            case ApplicationExitInfo.REASON_USER_REQUESTED:
            case ApplicationExitInfo.REASON_USER_STOPPED:
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
            case ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE:
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED:
                return KIND_NONE;
            default:
                return closedKind(onScreen);
        }
    }

    // A game in the background is closed silently, as any other app
    private static int closedKind(boolean onScreen) {
        return onScreen ? KIND_CLOSED : KIND_NONE;
    }

    // The reason, unless the description of the exit has it, and the stack of the main thread, the one an ANR is about
    static String describeAnr(String trace, String exitDescription) {
        StringBuilder text = new StringBuilder();
        int subject = trace.indexOf(ANR_SUBJECT);
        if (subject >= 0) {
            int end = trace.indexOf('\n', subject);
            String reason = trace.substring(subject + ANR_SUBJECT.length(), end < 0 ? trace.length() : end).trim();
            if (exitDescription == null || !exitDescription.contains(reason)) {
                text.append(reason).append("\n\n");
            }
        }
        int mainThread = trace.indexOf(ANR_MAIN_THREAD);
        if (mainThread >= 0) {
            int start = mainThread + 1;
            int end = trace.indexOf("\n\n", start);
            text.append(trace, start, end < 0 ? trace.length() : end).append('\n');
        }
        return text.toString();
    }

    private static List<GameSessions.Session> waitForEnd(Context context, GameSessions sessions) {
        ActivityManager activityManager = context.getSystemService(ActivityManager.class);
        long deadline = SystemClock.elapsedRealtime() + PROCESS_END_WAIT_MS;
        while (true) {
            List<GameSessions.Session> ended = new ArrayList<>();
            List<GameSessions.Session> all = sessions.list();
            List<ActivityManager.RunningAppProcessInfo> processes = all.isEmpty() ? null : activityManager.getRunningAppProcesses();
            for (GameSessions.Session session : all) {
                if (processes != null && !isRunning(session, processes)) {
                    ended.add(session);
                }
            }
            if (ended.size() == all.size() || SystemClock.elapsedRealtime() >= deadline) {
                return ended;
            }
            SystemClock.sleep(PROCESS_END_POLL_MS);
        }
    }

    private static boolean isRunning(GameSessions.Session session, List<ActivityManager.RunningAppProcessInfo> processes) {
        for (ActivityManager.RunningAppProcessInfo process : processes) {
            if (process.pid == session.pid && process.processName.equals(session.processName)) {
                return true;
            }
        }
        return false;
    }

    private static Result inspect(Context context, IFileEnvironment fileEnvironment, GameSessions.Session session) {
        boolean hasReport = !session.report.isEmpty();
        ExitRecord record = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? findExitRecord(context, session) : null;
        int kind;
        if (record != null) {
            kind = kindOf(record.reason, record.status, session.onScreen, hasReport);
        } else {
            kind = kindOf(ApplicationExitInfo.REASON_UNKNOWN, 0, session.onScreen && !endedByReboot(session), hasReport);
        }
        if (kind == KIND_NONE) {
            return null;
        }
        long freeStorage = new File(fileEnvironment.getEnderCoreDirPath()).getUsableSpace();
        if (kind == KIND_CLOSED) {
            boolean closedForMemory = session.lowMemory || record != null && record.reason == ApplicationExitInfo.REASON_LOW_MEMORY;
            Shortage shortage = closedForMemory ? Shortage.MEMORY : Shortage.find(session.report, freeStorage);
            return new Result(kind, shortage, session.instanceId, null, null);
        }
        String details = details(session, record);
        Shortage shortage = Shortage.find(session.report + details, freeStorage);
        return new Result(kind, shortage, session.instanceId, details, saveReport(fileEnvironment, session, record));
    }

    private static boolean endedByReboot(GameSessions.Session session) {
        return session.started < System.currentTimeMillis() - SystemClock.elapsedRealtime();
    }

    @TargetApi(Build.VERSION_CODES.R)
    private static ExitRecord findExitRecord(Context context, GameSessions.Session session) {
        ActivityManager activityManager = context.getSystemService(ActivityManager.class);
        for (int attempt = 1; ; attempt++) {
            ApplicationExitInfo info = null;
            for (ApplicationExitInfo candidate : activityManager.getHistoricalProcessExitReasons(null, session.pid, 0)) {
                if (candidate.getTimestamp() >= session.started && session.processName.equals(candidate.getProcessName())) {
                    info = candidate;
                    break;
                }
            }
            byte[] trace = info != null && hasTrace(info.getReason()) ? readTrace(info) : null;
            boolean complete = info != null && (trace != null || !hasTrace(info.getReason()));
            if (complete || attempt == RECORD_ATTEMPTS) {
                if (info == null) {
                    return null;
                }
                int reason = reasonOf(info.getReason(), info.getStatus(), info.getDescription(),
                        ActivityManager.isLowMemoryKillReportSupported());
                return new ExitRecord(reason, info.getStatus(), info.getDescription(), trace);
            }
            SystemClock.sleep(RECORD_WAIT_MS);
        }
    }

    // Finds the kills for memory that are recorded differently. Some devices can't tell them from any other SIGKILL.
    static int reasonOf(int reason, int status, String description, boolean reportsLowMemoryKills) {
        boolean killed = reason == ApplicationExitInfo.REASON_SIGNALED && status == SIGKILL && !reportsLowMemoryKills;
        boolean overLimit = reason == ApplicationExitInfo.REASON_OTHER && description != null && description.contains(MEMORY_LIMITER);
        return killed || overLimit ? ApplicationExitInfo.REASON_LOW_MEMORY : reason;
    }

    private static boolean hasTrace(int reason) {
        return reason == ApplicationExitInfo.REASON_ANR
                || reason == ApplicationExitInfo.REASON_CRASH_NATIVE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    @TargetApi(Build.VERSION_CODES.R)
    private static byte[] readTrace(ApplicationExitInfo info) {
        try (InputStream input = info.getTraceInputStream()) {
            return input == null ? null : readAtMost(input, MAX_TRACE_BYTES);
        } catch (IOException e) {
            Log.w(TAG, "Failed to read the trace of pid " + info.getPid(), e);
            return null;
        }
    }

    private static String details(GameSessions.Session session, ExitRecord record) {
        StringBuilder text = new StringBuilder();
        text.append("Process: ").append(session.processName).append(" (pid ").append(session.pid).append(")\n");
        if (record != null) {
            text.append("Exit: ").append(reasonName(record.reason)).append(", status ").append(record.status);
            if (record.description != null) {
                text.append(", ").append(record.description);
            }
            text.append('\n');
        }
        return text.append('\n').append(explanation(session, record)).toString();
    }

    // The tombstone says more than the report of the game process
    private static String explanation(GameSessions.Session session, ExitRecord record) {
        if (record == null || record.trace == null) {
            return session.report;
        }
        if (record.reason == ApplicationExitInfo.REASON_ANR) {
            return session.report.isEmpty()
                    ? describeAnr(new String(record.trace, StandardCharsets.UTF_8), record.description) : session.report;
        }
        try {
            return TombstoneReader.describe(record.trace);
        } catch (IOException e) {
            Log.w(TAG, "Failed to read the tombstone of pid " + session.pid, e);
            return session.report;
        }
    }

    private static String reasonName(int reason) {
        return reason >= 0 && reason < REASON_NAMES.length ? REASON_NAMES[reason] : String.valueOf(reason);
    }

    // Replaces the report of the previous crash
    private static File saveReport(IFileEnvironment fileEnvironment, GameSessions.Session session, ExitRecord record) {
        File dir = new File(fileEnvironment.getCrashReportDirPath());
        FileUtils.removeFiles(dir);
        try {
            if (!dir.mkdirs()) {
                throw new IOException("Failed to create " + dir.getAbsolutePath());
            }
            FileUtils.copy(session.file, new File(dir, FILE_SESSION));
            if (record != null && record.trace != null) {
                String name = record.reason == ApplicationExitInfo.REASON_ANR ? FILE_ANR : FILE_TOMBSTONE;
                try (FileOutputStream output = new FileOutputStream(new File(dir, name))) {
                    output.write(record.trace);
                }
            }
            return dir;
        } catch (IOException e) {
            Log.e(TAG, "Failed to save the crash report", e);
            return null;
        }
    }

    private static byte[] readAtMost(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 13];
        int length;
        while (output.size() < limit
                && (length = input.read(buffer, 0, Math.min(buffer.length, limit - output.size()))) > 0) {
            output.write(buffer, 0, length);
        }
        return output.toByteArray();
    }
}
