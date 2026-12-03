package org.endercore.android.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.endercore.android.TestFiles;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

public class GameSessionsTest {
    private static final String PROCESS = "me.effently.moddedmcpe:game";
    private static final String INSTANCE = "abc12345-0.6.1";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private GameSessions sessions;

    @Before
    public void setUp() {
        sessions = new GameSessions(new File(folder.getRoot(), "sessions"));
    }

    @Test
    public void startedSessionIsListed() throws Exception {
        assertTrue(sessions.list().isEmpty());
        long before = System.currentTimeMillis();

        File file = sessions.start(4321, PROCESS, INSTANCE, "0.6.1");

        assertEquals(1, sessions.list().size());
        GameSessions.Session session = sessions.list().get(0);
        assertEquals(file, session.file);
        assertEquals(4321, session.pid);
        assertEquals(PROCESS, session.processName);
        assertEquals(INSTANCE, session.instanceId);
        assertEquals("0.6.1", session.gameVersion);
        assertTrue(session.started >= before && session.started <= System.currentTimeMillis());
        assertEquals("", session.report);
        assertFalse(session.onScreen);
        assertFalse(session.lowMemory);
    }

    @Test
    public void marksAreChangedInPlace() throws Exception {
        File file = sessions.start(4321, PROCESS, INSTANCE, "0.6.1");
        GameSessions.appendReport(file, "signal 6 (SIGABRT)\n");
        long length = file.length();

        GameSessions.setMarks(file, true, false);

        assertMarks(file, true, false);
        GameSessions.setMarks(file, false, true);
        assertMarks(file, false, true);
        assertEquals(length, file.length());
        GameSessions.Session session = GameSessions.read(file);
        assertEquals(4321, session.pid);
        assertEquals("signal 6 (SIGABRT)", session.report);
    }

    private static void assertMarks(File file, boolean onScreen, boolean lowMemory) throws IOException {
        GameSessions.Session session = GameSessions.read(file);
        assertEquals(onScreen, session.onScreen);
        assertEquals(lowMemory, session.lowMemory);
    }

    @Test
    public void reportsFollowTheHeader() throws Exception {
        File file = sessions.start(4321, PROCESS, INSTANCE, "0.6.1");

        GameSessions.appendReport(file, "java.lang.IllegalStateException: pid=1\n\tat A.b(A.java:1)\n\n");
        GameSessions.appendReport(file, "signal 6 (SIGABRT)\n");

        GameSessions.Session session = GameSessions.read(file);
        assertEquals(4321, session.pid);
        assertEquals("java.lang.IllegalStateException: pid=1\n\tat A.b(A.java:1)\n\nsignal 6 (SIGABRT)", session.report);
    }

    @Test
    public void closedSessionStaysClosed() throws Exception {
        File file = sessions.start(4321, PROCESS, INSTANCE, "0.6.1");
        assertTrue(file.delete());

        GameSessions.appendReport(file, "signal 6 (SIGABRT)\n");
        GameSessions.setMarks(file, true, false);

        assertFalse(file.exists());
        assertTrue(sessions.list().isEmpty());
    }

    @Test
    public void launcherClosesSessionOfProcess() throws Exception {
        File closed = sessions.start(4321, PROCESS, INSTANCE, "0.6.1");
        File other = sessions.start(4322, PROCESS, INSTANCE, "0.6.1");

        sessions.close(4321);

        assertFalse(closed.exists());
        assertTrue(other.exists());
    }

    @Test
    public void newProcessWithTheSamePidStartsOver() throws Exception {
        GameSessions.appendReport(sessions.start(4321, PROCESS, INSTANCE, "0.6.1"), "signal 6 (SIGABRT)\n");

        sessions.start(4321, PROCESS, INSTANCE, "1.1.5");

        assertEquals(1, sessions.list().size());
        assertEquals("1.1.5", sessions.list().get(0).gameVersion);
        assertEquals("", sessions.list().get(0).report);
    }

    @Test
    public void fileWithoutHeaderIsNotSession() throws Exception {
        File file = new File(folder.getRoot(), "sessions/4321.txt");
        TestFiles.write(file, "signal 6 (SIGABRT)\n");

        assertThrows(IOException.class, () -> GameSessions.read(file));
        assertTrue(sessions.list().isEmpty());
    }
}
