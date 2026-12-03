package org.endercore.android.utils;

import static android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED;
import static android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
import static android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
import static android.app.ApplicationExitInfo.REASON_ANR;
import static android.app.ApplicationExitInfo.REASON_CRASH;
import static android.app.ApplicationExitInfo.REASON_CRASH_NATIVE;
import static android.app.ApplicationExitInfo.REASON_EXIT_SELF;
import static android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE;
import static android.app.ApplicationExitInfo.REASON_LOW_MEMORY;
import static android.app.ApplicationExitInfo.REASON_OTHER;
import static android.app.ApplicationExitInfo.REASON_SIGNALED;
import static android.app.ApplicationExitInfo.REASON_USER_REQUESTED;
import static org.endercore.android.utils.GameExitCheck.KIND_CRASH;
import static org.endercore.android.utils.GameExitCheck.KIND_FREEZE;
import static org.endercore.android.utils.GameExitCheck.KIND_LOW_MEMORY;
import static org.endercore.android.utils.GameExitCheck.KIND_NONE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.endercore.android.TestContext;
import org.endercore.android.TestFiles;
import org.endercore.android.interf.IFileEnvironment;
import org.endercore.android.interf.implemented.FileEnvironment;
import org.endercore.android.operator.instance.InstanceStorage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;

public class GameExitCheckTest {
    private static final int SIGABRT = 6;
    private static final int SIGKILL = 9;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static int kindOf(int reason, int status) {
        return GameExitCheck.kindOf(reason, status, IMPORTANCE_FOREGROUND, false);
    }

    @Test
    public void normalExitsAreNotShown() {
        assertEquals(KIND_NONE, kindOf(REASON_EXIT_SELF, 0));
        assertEquals(KIND_NONE, kindOf(REASON_SIGNALED, SIGKILL));
        assertEquals(KIND_NONE, kindOf(REASON_USER_REQUESTED, 0));
        assertEquals(KIND_NONE, kindOf(REASON_OTHER, 0));
    }

    @Test
    public void crashesAreShown() {
        assertEquals(KIND_CRASH, kindOf(REASON_CRASH, 0));
        assertEquals(KIND_CRASH, kindOf(REASON_CRASH_NATIVE, SIGABRT));
        assertEquals(KIND_CRASH, kindOf(REASON_INITIALIZATION_FAILURE, 0));
        assertEquals(KIND_CRASH, kindOf(REASON_SIGNALED, SIGABRT));
        assertEquals(KIND_CRASH, kindOf(REASON_EXIT_SELF, 1));
        assertEquals(KIND_FREEZE, kindOf(REASON_ANR, 0));
    }

    @Test
    public void reportOfTheGameProcessMeansCrash() {
        assertEquals(KIND_CRASH, GameExitCheck.kindOf(REASON_EXIT_SELF, 0, IMPORTANCE_CACHED, true));
        assertEquals(KIND_CRASH, GameExitCheck.kindOf(REASON_USER_REQUESTED, 0, IMPORTANCE_FOREGROUND, true));
        assertEquals(KIND_CRASH, GameExitCheck.kindOf(REASON_ANR, 0, IMPORTANCE_FOREGROUND, true));
    }

    @Test
    public void lowMemoryIsShownForGameOnScreen() {
        assertEquals(KIND_LOW_MEMORY, GameExitCheck.kindOf(REASON_LOW_MEMORY, 0, IMPORTANCE_FOREGROUND, false));
        assertEquals(KIND_LOW_MEMORY, GameExitCheck.kindOf(REASON_LOW_MEMORY, 0, IMPORTANCE_VISIBLE, false));
        assertEquals(KIND_NONE, GameExitCheck.kindOf(REASON_LOW_MEMORY, 0, IMPORTANCE_CACHED, false));
    }

    @Test
    public void killsForMemoryAreRecognized() {
        assertEquals(REASON_LOW_MEMORY, GameExitCheck.reasonOf(REASON_SIGNALED, SIGKILL, null, false));
        assertEquals(REASON_SIGNALED, GameExitCheck.reasonOf(REASON_SIGNALED, SIGKILL, null, true));
        assertEquals(REASON_SIGNALED, GameExitCheck.reasonOf(REASON_SIGNALED, SIGABRT, null, false));
        assertEquals(REASON_LOW_MEMORY, GameExitCheck.reasonOf(REASON_OTHER, 0, "MemoryLimiter:AnonSwap 3 GB", true));
        assertEquals(REASON_OTHER, GameExitCheck.reasonOf(REASON_OTHER, 0, "remove task", true));
        assertEquals(REASON_OTHER, GameExitCheck.reasonOf(REASON_OTHER, 0, null, true));
    }

    @Test
    public void anrIsDescribedByReasonAndMainThread() {
        String trace = "Subject: Input dispatching timed out (Waited 5003ms for MotionEvent)\n"
                + "\n"
                + "----- pid 4321 at 2026-12-02 08:00:00 -----\n"
                + "Cmd line: me.effently.moddedmcpe:game\n"
                + "\n"
                + "\"Signal Catcher\" daemon prio=10 tid=6 Runnable\n"
                + "  native: #00 pc 1 libart.so\n"
                + "\n"
                + "\"main\" prio=5 tid=1 Native\n"
                + "  native: #00 pc 2 libc.so (syscall+28)\n"
                + "  at android.app.NativeActivity.onSurfaceDestroyedNative(Native method)\n"
                + "\n"
                + "\"Thread-7\" prio=5 tid=12 Native\n"
                + "  native: #00 pc 3 libminecraftpe.so\n";

        String reason = "Input dispatching timed out (Waited 5003ms for MotionEvent)";
        String mainThread = "\"main\" prio=5 tid=1 Native\n"
                + "  native: #00 pc 2 libc.so (syscall+28)\n"
                + "  at android.app.NativeActivity.onSurfaceDestroyedNative(Native method)\n";

        assertEquals(reason + "\n\n" + mainThread, GameExitCheck.describeAnr(trace, null));
        assertEquals(reason + "\n\n" + mainThread, GameExitCheck.describeAnr(trace, "user request after error"));
        assertEquals(mainThread, GameExitCheck.describeAnr(trace, "user request after error: " + reason));
        assertEquals("", GameExitCheck.describeAnr("", null));
    }

    @Test
    public void dumpsOfTheRunAreFoundInAnyFolder() throws Exception {
        IFileEnvironment environment = new FileEnvironment(new TestContext(folder.getRoot()));
        File dataDir = new InstanceStorage(new File(environment.getInstanceDirPath("abc12345-1.26.70"))).getDataDir();
        File oldDump = new File(dataDir, "crash/old.dmp");
        TestFiles.write(oldDump, "");
        assertTrue(oldDump.setLastModified(System.currentTimeMillis() - 60_000));
        File crashedSession = new File(dataDir, "crash/new.crashedsession");
        TestFiles.write(crashedSession, "");
        File dump = new File(dataDir, "files/minidumps/new.dmp");
        TestFiles.write(dump, "");
        TestFiles.write(new File(dataDir, "files/options.txt"), "");
        File session = new GameSessions(new File(environment.getGameSessionsDirPath())).start(4321, "game", "abc12345-1.26.70", "1.26.70");
        File reportDir = new File(environment.getCrashReportDirPath());
        TestFiles.write(new File(reportDir, "session.txt"), TestFiles.read(session));

        assertEquals(new HashSet<>(Arrays.asList(crashedSession, dump)), new HashSet<>(GameExitCheck.gameDumps(reportDir, environment)));
        assertTrue(GameExitCheck.gameDumps(new File(folder.getRoot(), "missing"), environment).isEmpty());
    }
}
