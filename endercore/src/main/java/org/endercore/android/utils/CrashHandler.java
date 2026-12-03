package org.endercore.android.utils;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import org.endercore.android.interf.IFileEnvironment;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;

public class CrashHandler implements Thread.UncaughtExceptionHandler {
    private static final String TAG = "EnderCore-CrashHandler";
    private static final String CRASH_PROCESS_SUFFIX = ":crash";

    private static CrashHandler instance;
    private Context context;
    private Thread.UncaughtExceptionHandler defaultHandler;
    private Class<?> fatalActivityClass;
    // Only in the game process. Crashes are written into it, and the launcher shows them once the process is gone.
    private volatile File gameSession;
    private boolean onScreen;
    private boolean lowMemory;

    private CrashHandler() {}

    public static synchronized CrashHandler getInstance() {
        if (instance == null) {
            instance = new CrashHandler();
        }
        return instance;
    }

    public void init(Context context, Class<?> fatalActivityClass) {
        this.context = context.getApplicationContext();
        this.fatalActivityClass = fatalActivityClass;
        this.defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(this);
        Log.d(TAG, "Java crash handler initialized");
    }

    public synchronized void startGameSession(IFileEnvironment fileEnvironment, String gameVersion) {
        try {
            gameSession = new GameSessions(new File(fileEnvironment.getGameSessionsDirPath())).start(
                    android.os.Process.myPid(), getProcessName(), fileEnvironment.getActiveWorkspaceId(), gameVersion);
        } catch (IOException e) {
            Log.e(TAG, "Failed to start the game session", e);
        }
        updateMarks();
    }

    public synchronized void setOnScreen(boolean onScreen) {
        this.onScreen = onScreen;
        updateMarks();
    }

    public synchronized void setLowMemory() {
        lowMemory = true;
        updateMarks();
    }

    private void updateMarks() {
        File session = gameSession;
        if (session == null) {
            return;
        }
        try {
            GameSessions.setMarks(session, onScreen, lowMemory);
        } catch (IOException e) {
            Log.w(TAG, "Failed to update " + session, e);
        }
    }

    // The launcher doesn't look into the end of a process that closed its session
    public void endGameSession() {
        File session = gameSession;
        if (session != null && !session.delete()) {
            Log.w(TAG, "Failed to delete " + session);
        }
    }

    public void initNative() {
        File session = gameSession;
        if (session == null) {
            Log.e(TAG, "Native crash handler has no game session to write to");
            return;
        }
        try {
            if (initNative(session.getAbsolutePath())) {
                Log.d(TAG, "Native crash handler is ready");
            } else {
                Log.e(TAG, "Native crash handler failed to initialize");
            }
        } catch (Throwable e) {
            Log.e(TAG, "Failed to initialize native crash handler", e);
        }
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        try {
            boolean reported = report(e);
            // Before Android 9 the system shows its own window about every crash, on top of the launcher's
            if (reported && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                Log.e(TAG, "Uncaught exception in thread " + t.getName(), e);
            } else if (defaultHandler != null) {
                defaultHandler.uncaughtException(t, e);
            }
        } finally {
            // Without memory the report can fail too
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        }
    }

    // Returns whether the player will see the report
    private boolean report(Throwable e) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        e.printStackTrace(pw);
        String stackTrace = sw.toString();

        File session = gameSession;
        if (session == null) {
            return startFatalActivity(stackTrace);
        }
        try {
            GameSessions.appendReport(session, stackTrace);
        } catch (IOException ioException) {
            // Full storage has place for the beginning, and the launcher shows that
            Log.e(TAG, "Failed to write the whole crash into the game session", ioException);
        }
        return true;
    }

    private boolean startFatalActivity(String message) {
        try {
            String processName = getProcessName();
            // Don't restart FatalActivity from its own process
            if (processName.endsWith(CRASH_PROCESS_SUFFIX)) {
                Log.e(TAG, "Crash in the crash screen process: " + message);
                return false;
            }
            String fullMessage = "Process: " + processName + "\n\n" + message;

            Intent intent = new Intent(context, fatalActivityClass);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            intent.putExtra("FATAL_MESSAGES", fullMessage);
            LaunchContext.addToIntent(intent);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to start FatalActivity", e);
            return false;
        }
    }

    private String getProcessName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return android.app.Application.getProcessName();
        }
        try {
            return FileUtils.readFileAsString(new File("/proc/self/cmdline")).trim();
        } catch (IOException e) {
            return "Unknown Process";
        }
    }

    private native boolean initNative(String sessionPath);
}
