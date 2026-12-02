package org.endercore.android.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class TombstoneReaderTest {
    private static final int ARM32 = 0;
    private static final int ARM64 = 1;

    // Writes protobuf, the field numbers are those of tombstone.proto
    private static final class Message {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Message number(int field, long value) {
            varint((long) field << 3);
            varint(value);
            return this;
        }

        Message text(int field, String value) {
            return block(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Message message(int field, Message value) {
            return block(field, value.bytes.toByteArray());
        }

        Message fixed(int field, int size) {
            varint((long) field << 3 | (size == 8 ? 1 : 5));
            bytes.write(new byte[size], 0, size);
            return this;
        }

        private Message block(int field, byte[] value) {
            varint((long) field << 3 | 2);
            varint(value.length);
            bytes.write(value, 0, value.length);
            return this;
        }

        private void varint(long value) {
            while ((value & ~0x7fL) != 0) {
                bytes.write((int) (value & 0x7f | 0x80));
                value >>>= 7;
            }
            bytes.write((int) value);
        }

        byte[] toBytes() {
            return bytes.toByteArray();
        }
    }

    private static Message thread(int id, String name, Message... frames) {
        Message thread = new Message().number(1, id).text(2, name)
                .message(3, new Message().text(1, "x0").number(2, -1));
        for (Message frame : frames) {
            thread.message(4, frame);
        }
        return new Message().number(1, id).message(2, thread);
    }

    private static Message frame(long relativePc, String file) {
        return new Message().number(1, relativePc).number(2, 0x7f00000000L + relativePc).number(3, 0x7ff0).text(6, file);
    }

    @Test
    public void describesAbort() throws Exception {
        Message tombstone = new Message()
                .number(1, ARM64)
                .text(2, "HONOR/fingerprint")
                .number(5, 4321)
                .number(6, 4400)
                .text(9, "me.effently.moddedmcpe:game")
                .message(10, new Message().number(1, 6).text(2, "SIGABRT").number(3, -6).text(4, "SI_TKILL"))
                .text(14, "JNI DETECTED ERROR IN APPLICATION: JNI CallBooleanMethodV called with pending exception")
                .message(16, thread(4321, "main", frame(0x10, "/system/lib64/libutils.so")))
                .message(16, thread(4400, "Thread-7",
                        frame(0x4f7e4, "/apex/com.android.runtime/lib64/bionic/libc.so").text(4, "abort").number(5, 164).text(8, "058e3ec9"),
                        frame(0x1234567, "/data/app/libminecraftpe.so")))
                .number(20, 12);

        assertEquals("pid: 4321, tid: 4400, name: Thread-7  >>> me.effently.moddedmcpe:game <<<\n"
                + "signal 6 (SIGABRT), code -6 (SI_TKILL), fault addr --------\n"
                + "Abort message: 'JNI DETECTED ERROR IN APPLICATION: JNI CallBooleanMethodV called with pending exception'\n"
                + "\n"
                + "backtrace:\n"
                + "      #00 pc 000000000004f7e4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164) (BuildId: 058e3ec9)\n"
                + "      #01 pc 0000000001234567  /data/app/libminecraftpe.so\n",
                TombstoneReader.describe(tombstone.toBytes()));
    }

    @Test
    public void describesFaultOf32BitProcess() throws Exception {
        Message tombstone = new Message()
                .number(1, ARM32)
                .number(5, 100)
                .number(6, 100)
                .message(10, new Message().number(1, 11).text(2, "SIGSEGV").number(3, 1).text(4, "SEGV_MAPERR")
                        .number(8, 1).number(9, 0x10))
                .message(15, new Message().text(1, "null pointer dereference"))
                .message(16, thread(100, "main", frame(0x1234, "/data/app/libminecraftpe.so")));

        assertEquals("pid: 100, tid: 100, name: main  >>>  <<<\n"
                + "signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x00000010\n"
                + "Cause: null pointer dereference\n"
                + "\n"
                + "backtrace:\n"
                + "      #00 pc 00001234  /data/app/libminecraftpe.so\n",
                TombstoneReader.describe(tombstone.toBytes()));
    }

    @Test
    public void namesTheSenderOfTheSignal() throws Exception {
        Message tombstone = new Message()
                .message(10, new Message().number(1, 11).text(2, "SIGSEGV").number(3, 0).text(4, "SI_USER")
                        .number(5, 1).number(6, 2000).number(7, 999));

        assertEquals("pid: 0, tid: 0, name:   >>>  <<<\n"
                + "signal 11 (SIGSEGV), code 0 (SI_USER from pid 999, uid 2000), fault addr --------\n",
                TombstoneReader.describe(tombstone.toBytes()));
    }

    // Newer versions of Android add fields
    @Test
    public void skipsUnknownFields() throws Exception {
        Message tombstone = new Message()
                .fixed(200, 4)
                .fixed(201, 8)
                .number(202, Long.MIN_VALUE)
                .text(203, "new")
                .text(14, "message");

        assertEquals("pid: 0, tid: 0, name:   >>>  <<<\nAbort message: 'message'\n", TombstoneReader.describe(tombstone.toBytes()));
    }

    @Test
    public void damagedTombstoneIsAnError() {
        byte[] tombstone = new Message().number(5, 4321).text(14, "message").toBytes();

        assertThrows(IOException.class, () -> TombstoneReader.describe(Arrays.copyOf(tombstone, tombstone.length - 1)));
        assertThrows(IOException.class, () -> TombstoneReader.describe("Subject: Input dispatching timed out".getBytes(StandardCharsets.UTF_8)));
    }
}
