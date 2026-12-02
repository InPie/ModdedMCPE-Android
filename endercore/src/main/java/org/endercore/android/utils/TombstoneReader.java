package org.endercore.android.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Text of the tombstone that Android 12+ keeps with the exit record of a native crash. A tombstone is
// protobuf (system/core/debuggerd/proto/tombstone.proto). Only what explains the crash is read: the
// signal, the abort message, the likely cause and the stack of the crashed thread, in the layout of
// the system's text tombstones.
public final class TombstoneReader {
    // Field numbers of tombstone.proto
    private static final int TOMBSTONE_ARCH = 1;
    private static final int TOMBSTONE_PID = 5;
    private static final int TOMBSTONE_TID = 6;
    private static final int TOMBSTONE_COMMAND_LINE = 9;
    private static final int TOMBSTONE_SIGNAL = 10;
    private static final int TOMBSTONE_ABORT_MESSAGE = 14;
    private static final int TOMBSTONE_CAUSES = 15;
    private static final int TOMBSTONE_THREADS = 16;
    private static final int SIGNAL_NUMBER = 1;
    private static final int SIGNAL_NAME = 2;
    private static final int SIGNAL_CODE = 3;
    private static final int SIGNAL_CODE_NAME = 4;
    private static final int SIGNAL_HAS_SENDER = 5;
    private static final int SIGNAL_SENDER_UID = 6;
    private static final int SIGNAL_SENDER_PID = 7;
    private static final int SIGNAL_HAS_FAULT_ADDRESS = 8;
    private static final int SIGNAL_FAULT_ADDRESS = 9;
    private static final int CAUSE_HUMAN_READABLE = 1;
    private static final int MAP_ENTRY_KEY = 1;
    private static final int MAP_ENTRY_VALUE = 2;
    private static final int THREAD_NAME = 2;
    private static final int THREAD_BACKTRACE = 4;
    private static final int FRAME_REL_PC = 1;
    private static final int FRAME_FUNCTION_NAME = 4;
    private static final int FRAME_FUNCTION_OFFSET = 5;
    private static final int FRAME_FILE_NAME = 6;
    private static final int FRAME_BUILD_ID = 8;
    // Architecture values of 32-bit processes
    private static final int ARCH_ARM32 = 0;
    private static final int ARCH_X86 = 2;

    private TombstoneReader() {
    }

    public static String describe(byte[] tombstone) throws IOException {
        ProtoReader reader = new ProtoReader(tombstone, 0, tombstone.length);
        int arch = ARCH_ARM32;
        long pid = 0;
        long tid = 0;
        StringBuilder commandLine = new StringBuilder();
        ProtoReader signal = null;
        String abortMessage = "";
        List<String> causes = new ArrayList<>();
        Map<Long, ProtoReader> threads = new HashMap<>();
        while (reader.next()) {
            switch (reader.field()) {
                case TOMBSTONE_ARCH:
                    arch = (int) reader.varint();
                    break;
                case TOMBSTONE_PID:
                    pid = reader.varint();
                    break;
                case TOMBSTONE_TID:
                    tid = reader.varint();
                    break;
                case TOMBSTONE_COMMAND_LINE:
                    if (commandLine.length() > 0) {
                        commandLine.append(' ');
                    }
                    commandLine.append(reader.string());
                    break;
                case TOMBSTONE_SIGNAL:
                    signal = reader.message();
                    break;
                case TOMBSTONE_ABORT_MESSAGE:
                    abortMessage = reader.string();
                    break;
                case TOMBSTONE_CAUSES:
                    causes.add(readCause(reader.message()));
                    break;
                case TOMBSTONE_THREADS:
                    readThreadEntry(reader.message(), threads);
                    break;
                default:
                    reader.skip();
            }
        }
        int addressDigits = arch == ARCH_ARM32 || arch == ARCH_X86 ? 8 : 16;

        String threadName = "";
        List<String> frames = new ArrayList<>();
        ProtoReader thread = threads.get(tid);
        if (thread != null) {
            while (thread.next()) {
                if (thread.field() == THREAD_NAME) {
                    threadName = thread.string();
                } else if (thread.field() == THREAD_BACKTRACE) {
                    frames.add(formatFrame(thread.message(), frames.size(), addressDigits));
                } else {
                    thread.skip();
                }
            }
        }

        StringBuilder text = new StringBuilder();
        text.append("pid: ").append(pid).append(", tid: ").append(tid).append(", name: ").append(threadName)
                .append("  >>> ").append(commandLine).append(" <<<\n");
        if (signal != null) {
            appendSignal(text, signal, addressDigits);
        }
        if (!abortMessage.isEmpty()) {
            text.append("Abort message: '").append(abortMessage).append("'\n");
        }
        for (String cause : causes) {
            text.append("Cause: ").append(cause).append('\n');
        }
        if (!frames.isEmpty()) {
            text.append("\nbacktrace:\n");
            for (String frame : frames) {
                text.append(frame).append('\n');
            }
        }
        return text.toString();
    }

    private static void appendSignal(StringBuilder text, ProtoReader signal, int addressDigits) throws IOException {
        long number = 0;
        String name = "";
        long code = 0;
        String codeName = "";
        boolean hasSender = false;
        long senderUid = 0;
        long senderPid = 0;
        boolean hasFaultAddress = false;
        long faultAddress = 0;
        while (signal.next()) {
            switch (signal.field()) {
                case SIGNAL_NUMBER:
                    number = signal.varint();
                    break;
                case SIGNAL_NAME:
                    name = signal.string();
                    break;
                case SIGNAL_CODE:
                    code = signal.varint();
                    break;
                case SIGNAL_CODE_NAME:
                    codeName = signal.string();
                    break;
                case SIGNAL_HAS_SENDER:
                    hasSender = signal.varint() != 0;
                    break;
                case SIGNAL_SENDER_UID:
                    senderUid = signal.varint();
                    break;
                case SIGNAL_SENDER_PID:
                    senderPid = signal.varint();
                    break;
                case SIGNAL_HAS_FAULT_ADDRESS:
                    hasFaultAddress = signal.varint() != 0;
                    break;
                case SIGNAL_FAULT_ADDRESS:
                    faultAddress = signal.varint();
                    break;
                default:
                    signal.skip();
            }
        }
        // int32 fields come as 64-bit varints, the cast brings back their sign
        text.append("signal ").append((int) number).append(" (").append(name).append("), code ").append((int) code)
                .append(" (").append(codeName);
        if (hasSender) {
            text.append(" from pid ").append((int) senderPid).append(", uid ").append((int) senderUid);
        }
        text.append("), fault addr ")
                .append(hasFaultAddress ? "0x" + hex(faultAddress, addressDigits) : "--------").append('\n');
    }

    private static String formatFrame(ProtoReader frame, int index, int addressDigits) throws IOException {
        long relativePc = 0;
        String functionName = "";
        long functionOffset = 0;
        String fileName = "";
        String buildId = "";
        while (frame.next()) {
            switch (frame.field()) {
                case FRAME_REL_PC:
                    relativePc = frame.varint();
                    break;
                case FRAME_FUNCTION_NAME:
                    functionName = frame.string();
                    break;
                case FRAME_FUNCTION_OFFSET:
                    functionOffset = frame.varint();
                    break;
                case FRAME_FILE_NAME:
                    fileName = frame.string();
                    break;
                case FRAME_BUILD_ID:
                    buildId = frame.string();
                    break;
                default:
                    frame.skip();
            }
        }
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "      #%02d pc %s  %s", index,
                hex(relativePc, addressDigits), fileName));
        if (!functionName.isEmpty()) {
            text.append(" (").append(functionName).append('+').append(functionOffset).append(')');
        }
        if (!buildId.isEmpty()) {
            text.append(" (BuildId: ").append(buildId).append(')');
        }
        return text.toString();
    }

    private static String readCause(ProtoReader cause) throws IOException {
        String text = "";
        while (cause.next()) {
            if (cause.field() == CAUSE_HUMAN_READABLE) {
                text = cause.string();
            } else {
                cause.skip();
            }
        }
        return text;
    }

    // An entry of map<uint32, Thread>, keyed by the thread id
    private static void readThreadEntry(ProtoReader entry, Map<Long, ProtoReader> threads) throws IOException {
        long id = 0;
        ProtoReader thread = null;
        while (entry.next()) {
            if (entry.field() == MAP_ENTRY_KEY) {
                id = entry.varint();
            } else if (entry.field() == MAP_ENTRY_VALUE) {
                thread = entry.message();
            } else {
                entry.skip();
            }
        }
        if (thread != null) {
            threads.put(id, thread);
        }
    }

    private static String hex(long value, int digits) {
        StringBuilder text = new StringBuilder(Long.toHexString(value));
        while (text.length() < digits) {
            text.insert(0, '0');
        }
        return text.toString();
    }

    // Goes through the fields of one message, a nested message gets a reader of its own
    private static final class ProtoReader {
        private static final int WIRE_VARINT = 0;
        private static final int WIRE_FIXED64 = 1;
        private static final int WIRE_LENGTH_DELIMITED = 2;
        private static final int WIRE_FIXED32 = 5;

        private final byte[] data;
        private final int end;
        private int position;
        private int field;
        private int wireType;

        ProtoReader(byte[] data, int start, int end) {
            this.data = data;
            this.position = start;
            this.end = end;
        }

        boolean next() throws IOException {
            if (position >= end) {
                return false;
            }
            long tag = readVarint();
            field = (int) (tag >>> 3);
            wireType = (int) (tag & 7);
            return true;
        }

        int field() {
            return field;
        }

        long varint() throws IOException {
            expect(WIRE_VARINT);
            return readVarint();
        }

        String string() throws IOException {
            ProtoReader bytes = message();
            return new String(data, bytes.position, bytes.end - bytes.position, StandardCharsets.UTF_8);
        }

        ProtoReader message() throws IOException {
            expect(WIRE_LENGTH_DELIMITED);
            long length = readVarint();
            if (length < 0 || length > end - position) {
                throw broken();
            }
            int start = position;
            position += (int) length;
            return new ProtoReader(data, start, position);
        }

        void skip() throws IOException {
            switch (wireType) {
                case WIRE_VARINT:
                    readVarint();
                    break;
                case WIRE_FIXED64:
                    advance(8);
                    break;
                case WIRE_LENGTH_DELIMITED:
                    message();
                    break;
                case WIRE_FIXED32:
                    advance(4);
                    break;
                default:
                    throw broken();
            }
        }

        private void expect(int type) throws IOException {
            if (wireType != type) {
                throw broken();
            }
        }

        private void advance(int count) throws IOException {
            if (count > end - position) {
                throw broken();
            }
            position += count;
        }

        private long readVarint() throws IOException {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (position >= end) {
                    throw broken();
                }
                byte b = data[position++];
                value |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) {
                    return value;
                }
            }
            throw broken();
        }

        private static IOException broken() {
            return new IOException("The tombstone is damaged");
        }
    }
}
