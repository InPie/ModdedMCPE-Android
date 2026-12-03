package org.endercore.android.utils;

// What a game can run out of. The player can help with that without reading the technical details of an error.
public enum Shortage {
    STORAGE("ENOSPC", "No space left on device", "database or disk is full"),
    MEMORY("OutOfMemoryError", "bad_alloc", "out of memory", "Out of memory", "Cannot allocate memory");

    // With less than this a game can't save its files, and the error it ends with may not mention that
    private static final long LOW_STORAGE_BYTES = 50 << 20;

    private final String[] signs;

    Shortage(String... signs) {
        this.signs = signs;
    }

    // Returns null when neither the text of the error nor the free storage points to a shortage
    public static Shortage find(String error, long freeStorageBytes) {
        for (Shortage shortage : values()) {
            for (String sign : shortage.signs) {
                if (error.contains(sign)) {
                    return shortage;
                }
            }
        }
        return freeStorageBytes < LOW_STORAGE_BYTES ? STORAGE : null;
    }
}
