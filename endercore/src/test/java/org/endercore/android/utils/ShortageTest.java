package org.endercore.android.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ShortageTest {
    private static final long MB = 1 << 20;
    private static final long ENOUGH = 1024 * MB;

    private static Shortage find(String error) {
        return Shortage.find(error, ENOUGH);
    }

    @Test
    public void storageIsNamedByErrors() {
        assertEquals(Shortage.STORAGE, find("java.io.IOException: write failed: ENOSPC (No space left on device)"));
        assertEquals(Shortage.STORAGE, find("IO error: /data/db/000012.log: No space left on device"));
        assertEquals(Shortage.STORAGE, find("android.database.sqlite.SQLiteFullException: database or disk is full (code 13)"));
    }

    @Test
    public void memoryIsNamedByErrors() {
        assertEquals(Shortage.MEMORY, find("java.lang.OutOfMemoryError: Failed to allocate a 64000016 byte allocation"));
        assertEquals(Shortage.MEMORY, find("Abort message: 'terminating with uncaught exception of type std::bad_alloc: std::bad_alloc'"));
        assertEquals(Shortage.MEMORY, find("exception St9bad_alloc\npc libc.so + 0x1234"));
        assertEquals(Shortage.MEMORY, find("dlopen failed: couldn't map \"libminecraftpe.so\" segment 1: Out of memory"));
    }

    @Test
    public void fullStorageIsShortageWithAnyError() {
        assertEquals(Shortage.STORAGE, Shortage.find("signal 11 (SIGSEGV)", 0));
        assertEquals(Shortage.STORAGE, Shortage.find("", 49 * MB));
        assertEquals(Shortage.MEMORY, Shortage.find("exception St9bad_alloc", 0));
    }

    @Test
    public void otherErrorsAreNoShortage() {
        assertNull(find("signal 11 (SIGSEGV), code 1, fault addr 0x00000000"));
        assertNull(Shortage.find("java.lang.IllegalStateException", 50 * MB));
        assertNull(find(""));
    }
}
