// Report of a native crash of the game. On a fatal signal the handler writes it into the file of the game
// session, which the launcher reads once the process is gone. Then the handlers of the system and of the
// game (1.0+ have breakpad) take their own dumps.

#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <typeinfo>

#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

#include <android/api-level.h>
#include <android/log.h>

#include "include/xhook.h"

#define LOG_TAG "EnderCore-CrashHandler-Native"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Defined in endercore.cpp
bool runs_in_native_bridge();
extern void* g_mcpeHandle;

// libunwind of the NDK, which comes without its header. Registers have their DWARF numbers there.
extern "C" {
int unw_getcontext(void* context);
int unw_init_local(void* cursor, void* context);
int unw_get_reg(void* cursor, int number, uintptr_t* value);
int unw_set_reg(void* cursor, int number, uintptr_t value);
int unw_step(void* cursor);
}

namespace {

// UNW_REG_IP
constexpr int kInstructionPointer = -1;
// In 64-bit words. The largest cursor and context of libunwind take about a third of it.
constexpr size_t kUnwindBufferSize = 256;

constexpr int kSignals[] = {SIGSEGV, SIGABRT, SIGFPE, SIGILL, SIGBUS, SIGTRAP, SIGSYS};
constexpr size_t kSignalCount = sizeof(kSignals) / sizeof(kSignals[0]);
constexpr size_t kMaxFrames = 64;
constexpr size_t kAddressDigits = sizeof(uintptr_t) * 2;
// PR_GET_NAME fills 16 bytes
constexpr size_t kThreadNameSize = 16;
// Limit for the report and the dumps of the system and the game together
constexpr unsigned kCrashSeconds = 20;
// A process that can't get a block of this size has used up its addresses
constexpr size_t kProbeSize = 16 << 20;

// Formats text into a fixed buffer and writes it out with write(2). Everything the signal handler calls is
// like that: no allocation, no stdio, no JNI.
class ReportWriter {
public:
    bool open(const char* path) {
        fd_ = ::open(path, O_WRONLY | O_APPEND | O_CLOEXEC);
        return isOpen();
    }

    bool isOpen() const { return fd_ >= 0; }

    ReportWriter& text(const char* value) {
        while (*value != '\0') {
            put(*value++);
        }
        return *this;
    }

    ReportWriter& decimal(long long value, size_t width = 0) {
        char digits[20];
        size_t count = 0;
        unsigned long long magnitude = value < 0 ? 0ULL - static_cast<unsigned long long>(value)
                                                 : static_cast<unsigned long long>(value);
        do {
            digits[count++] = static_cast<char>('0' + magnitude % 10);
            magnitude /= 10;
        } while (magnitude != 0);
        if (value < 0) {
            put('-');
        }
        putReversed(digits, count, width);
        return *this;
    }

    ReportWriter& hex(uintptr_t value, size_t width = 0) {
        char digits[kAddressDigits];
        size_t count = 0;
        do {
            digits[count++] = "0123456789abcdef"[value & 0xf];
            value >>= 4;
        } while (value != 0);
        putReversed(digits, count, width);
        return *this;
    }

    void flush() {
        size_t written = 0;
        while (written < length_) {
            ssize_t result = write(fd_, buffer_ + written, length_ - written);
            if (result < 0 && errno == EINTR) {
                continue;
            }
            if (result <= 0) {
                break;
            }
            written += static_cast<size_t>(result);
        }
        length_ = 0;
    }

private:
    void put(char c) {
        if (length_ == sizeof(buffer_)) {
            flush();
        }
        buffer_[length_++] = c;
    }

    // The digits are padded with zeros to the width
    void putReversed(const char* digits, size_t count, size_t width) {
        for (size_t i = count; i < width; ++i) {
            put('0');
        }
        while (count > 0) {
            put(digits[--count]);
        }
    }

    int fd_ = -1;
    char buffer_[256];
    size_t length_ = 0;
};

// The handlers from before this library changed anything
struct sigaction g_systemActions[kSignalCount];
// The handlers of the game, SIG_DFL where it has none
struct sigaction g_gameActions[kSignalCount];
// The SIGSEGV handler of xhook
struct sigaction g_xhookAction;
bool g_callsSystem = false;
bool g_callsGame = false;

// From the C++ library of the game, which knows the exceptions that the game throws. 0.6 and 0.7.0 have only the first.
void* (*g_exceptionGlobals)() = nullptr;
const std::type_info* (*g_currentExceptionType)() = nullptr;

// Static because signal stacks are small
ReportWriter g_report;
// Set by the first thread that crashes
std::atomic<bool> g_crashed{false};

// kSignalCount if the signal isn't handled here
size_t indexOf(int signal) {
    size_t index = 0;
    while (index < kSignalCount && kSignals[index] != signal) {
        ++index;
    }
    return index;
}

const char* signalName(int signal) {
    switch (signal) {
        case SIGSEGV: return "SIGSEGV";
        case SIGABRT: return "SIGABRT";
        case SIGFPE: return "SIGFPE";
        case SIGILL: return "SIGILL";
        case SIGBUS: return "SIGBUS";
        case SIGTRAP: return "SIGTRAP";
        case SIGSYS: return "SIGSYS";
        default: return "?";
    }
}

// General registers in the order of their DWARF numbers
#if defined(__aarch64__)
const char* const kRegisterNames[] = {"x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10", "x11",
                                      "x12", "x13", "x14", "x15", "x16", "x17", "x18", "x19", "x20", "x21",
                                      "x22", "x23", "x24", "x25", "x26", "x27", "x28", "fp", "lr", "sp"};
#elif defined(__arm__)
const char* const kRegisterNames[] = {"r0", "r1", "r2", "r3", "r4", "r5", "r6", "r7", "r8", "r9", "r10", "fp",
                                      "ip", "sp", "lr"};
#elif defined(__x86_64__)
const char* const kRegisterNames[] = {"rax", "rdx", "rcx", "rbx", "rsi", "rdi", "rbp", "rsp", "r8", "r9", "r10",
                                      "r11", "r12", "r13", "r14", "r15"};
constexpr int kRegisterIndexes[] = {REG_RAX, REG_RDX, REG_RCX, REG_RBX, REG_RSI, REG_RDI, REG_RBP, REG_RSP,
                                    REG_R8, REG_R9, REG_R10, REG_R11, REG_R12, REG_R13, REG_R14, REG_R15};
#elif defined(__i386__)
const char* const kRegisterNames[] = {"eax", "ecx", "edx", "ebx", "esp", "ebp", "esi", "edi"};
constexpr int kRegisterIndexes[] = {REG_EAX, REG_ECX, REG_EDX, REG_EBX, REG_ESP, REG_EBP, REG_ESI, REG_EDI};
#endif
constexpr size_t kRegisterCount = sizeof(kRegisterNames) / sizeof(kRegisterNames[0]);

uintptr_t registerValue(const ucontext_t* context, size_t number) {
#if defined(__aarch64__)
    return number < 31 ? context->uc_mcontext.regs[number] : context->uc_mcontext.sp;
#elif defined(__arm__)
    // The fields from arm_r0 to arm_lr follow each other
    return (&context->uc_mcontext.arm_r0)[number];
#else
    return context->uc_mcontext.gregs[kRegisterIndexes[number]];
#endif
}

uintptr_t programCounter(const ucontext_t* context) {
#if defined(__aarch64__)
    return context->uc_mcontext.pc;
#elif defined(__arm__)
    return context->uc_mcontext.arm_pc;
#elif defined(__x86_64__)
    return context->uc_mcontext.gregs[REG_RIP];
#elif defined(__i386__)
    return context->uc_mcontext.gregs[REG_EIP];
#endif
}

// Where the crashed function returns to, 0 if it isn't in a register
uintptr_t linkRegister(const ucontext_t* context) {
#if defined(__aarch64__)
    return context->uc_mcontext.regs[30];
#elif defined(__arm__)
    return context->uc_mcontext.arm_lr;
#else
    return 0;
#endif
}

// Library, offset in it and the nearest exported symbol, as far as dladdr knows them
void writeLocation(ReportWriter& out, uintptr_t address) {
    Dl_info info;
    if (dladdr(reinterpret_cast<void*>(address), &info) == 0 || info.dli_fname == nullptr) {
        out.text("0x").hex(address, kAddressDigits);
        return;
    }
    const char* slash = strrchr(info.dli_fname, '/');
    out.text(slash != nullptr ? slash + 1 : info.dli_fname)
            .text(" + 0x").hex(address - reinterpret_cast<uintptr_t>(info.dli_fbase));
    if (info.dli_sname != nullptr && info.dli_saddr != nullptr) {
        out.text(" (").text(info.dli_sname)
                .text(" + 0x").hex(address - reinterpret_cast<uintptr_t>(info.dli_saddr)).text(")");
    }
}

void writeRegisters(ReportWriter& out, const ucontext_t* context) {
    out.text("registers:");
    for (size_t i = 0; i < kRegisterCount; ++i) {
        out.text(i % 4 == 0 ? "\n  " : "  ").text(kRegisterNames[i]).text(" ")
                .hex(registerValue(context, i), kAddressDigits);
    }
    out.text("\n");
}

// Puts the cursor at an address with the registers of the crash
void initCursor(void* cursor, const ucontext_t* context, uintptr_t pc) {
    alignas(16) static uint64_t unwindContext[kUnwindBufferSize];
    unw_getcontext(unwindContext);
    unw_init_local(cursor, unwindContext);
    // Setting the instruction pointer can move the stack pointer, so it goes before the other registers
    unw_set_reg(cursor, kInstructionPointer, pc);
    for (size_t i = 0; i < kRegisterCount; ++i) {
        unw_set_reg(cursor, static_cast<int>(i), registerValue(context, i));
    }
}

// Frames from the crashed instruction on. Every one goes out at once, the unwinder itself can crash on
// a damaged stack.
void writeBacktrace(ReportWriter& out, const ucontext_t* context) {
    alignas(16) static uint64_t cursor[kUnwindBufferSize];
    initCursor(cursor, context, programCounter(context));

    out.text("backtrace:\n");
    uintptr_t pc = programCounter(context);
    bool last = false;
    for (size_t frame = 0; frame < kMaxFrames; ++frame) {
        out.text("  #").decimal(static_cast<long long>(frame), 2).text(" ");
        writeLocation(out, pc);
        out.text("\n").flush();
        if (last) {
            break;
        }
        uintptr_t caller = 0;
        // Without success the caller can still be known, but not the frames above it
        last = unw_step(cursor) <= 0;
        unw_get_reg(cursor, kInstructionPointer, &caller);
        if (last && caller == pc) {
            if (frame > 0 || linkRegister(context) == 0) {
                break;
            }
            // The game called an address without code, the call came from here
            caller = linkRegister(context);
            initCursor(cursor, context, caller);
            last = false;
        }
        if (caller == 0) {
            break;
        }
        pc = caller;
    }
}

// Mangled type of the exception that the game didn't catch, like St9bad_alloc
void writeException(ReportWriter& out) {
    // In a thread that has never thrown anything the second function can allocate memory
    if (g_exceptionGlobals == nullptr || g_currentExceptionType == nullptr || g_exceptionGlobals() == nullptr) {
        return;
    }
    const std::type_info* type = g_currentExceptionType();
    if (type != nullptr) {
        out.text("exception ").text(type->name()).text("\n");
    }
}

// Without memory a game can crash anywhere, usually on the null pointer it got instead of a block.
// Shortage.java looks for these words.
void writeMemoryShortage(ReportWriter& out) {
    void* block = mmap(nullptr, kProbeSize, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (block != MAP_FAILED) {
        munmap(block, kProbeSize);
        return;
    }
    out.text("out of memory: no free block of ").decimal(kProbeSize >> 20).text(" MB\n");
}

void writeReport(ReportWriter& out, int signal, const siginfo_t* info, const ucontext_t* context) {
    out.text("signal ").decimal(signal).text(" (").text(signalName(signal)).text("), code ").decimal(info->si_code);
    // A signal sent by a process carries the sender instead of an address
    if (info->si_code > 0) {
        out.text(", fault addr 0x").hex(reinterpret_cast<uintptr_t>(info->si_addr), kAddressDigits);
    }
    char threadName[kThreadNameSize] = {};
    prctl(PR_GET_NAME, reinterpret_cast<unsigned long>(threadName));
    out.text("\nthread ").decimal(gettid()).text(" (").text(threadName).text(")\n");
    writeException(out);
    writeMemoryShortage(out);
    out.text("pc ");
    writeLocation(out, programCounter(context));
    if (linkRegister(context) != 0) {
        out.text("\nlr ");
        writeLocation(out, linkRegister(context));
    }
    out.text("\n\n");
    writeRegisters(out, context);
    out.text("\n").flush();
    writeBacktrace(out, context);
    out.text("\n").flush();
}

void callHandler(const struct sigaction& action, int signal, siginfo_t* info, void* context) {
    if (action.sa_handler == SIG_DFL || action.sa_handler == SIG_IGN) {
        return;
    }
    if ((action.sa_flags & SA_SIGINFO) != 0) {
        action.sa_sigaction(signal, info, context);
    } else {
        action.sa_handler(signal);
    }
}

// Ends the process with the default action of the signal
[[noreturn]] void endProcess(int signal, siginfo_t* info) {
    struct sigaction defaults = {};
    defaults.sa_handler = SIG_DFL;
    sigaction(signal, &defaults, nullptr);
    sigset_t signals;
    sigemptyset(&signals);
    sigaddset(&signals, signal);
    sigprocmask(SIG_UNBLOCK, &signals, nullptr);
    // ART keeps a handler of its own for SIGSEGV. It takes the first signal and only then sets the default action.
    while (true) {
        syscall(SYS_rt_tgsigqueueinfo, getpid(), gettid(), signal, info);
    }
}

void handleSignal(int signal, siginfo_t* info, void* context) {
    if (signal == SIGSEGV) {
        // Jumps out of here if it is a fault that xhook expects while it reads the libraries
        callHandler(g_xhookAction, signal, info, context);
    }
    if (g_crashed.exchange(true)) {
        // The thread that crashed first ends the process
        while (true) {
            pause();
        }
    }
    // A handler below can get stuck, for example on a lock that another thread holds. Then SIGALRM ends the process.
    alarm(kCrashSeconds);
    writeReport(g_report, signal, info, static_cast<const ucontext_t*>(context));
    size_t index = indexOf(signal);
    // The system goes first: breakpad resets the signal, and after that the dump of the system has no fault address
    if (g_callsSystem) {
        callHandler(g_systemActions[index], signal, info, context);
    }
    if (g_callsGame) {
        callHandler(g_gameActions[index], signal, info, context);
    }
    endProcess(signal, info);
}

// sigaction as the game calls it. Its handlers are kept aside for handleSignal instead of replacing it.
int gameSigaction(int signal, const struct sigaction* action, struct sigaction* old) {
    size_t index = indexOf(signal);
    if (index == kSignalCount || !g_report.isOpen()) {
        return sigaction(signal, action, old);
    }
    struct sigaction& gameAction = g_gameActions[index];
    const struct sigaction& systemAction = g_systemActions[index];
    if (old != nullptr) {
        *old = gameAction.sa_handler != SIG_DFL ? gameAction : systemAction;
    }
    if (action != nullptr) {
        // When breakpad fails to take a dump, it puts back what it got here as the old handler
        gameAction = action->sa_sigaction != systemAction.sa_sigaction ? *action : (struct sigaction) {};
    }
    return 0;
}

}  // namespace

// Called from JNI_OnLoad, before its xhook_refresh, which sets the handler of xhook
void crash_handler_register_hooks() {
    for (size_t i = 0; i < kSignalCount; ++i) {
        sigaction(kSignals[i], nullptr, &g_systemActions[i]);
    }
    if (xhook_register(".*libminecraftpe\\.so$", "sigaction", reinterpret_cast<void*>(gameSigaction), nullptr) != 0) {
        LOGE("Failed to register the hook of sigaction");
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_endercore_android_utils_CrashHandler_initNative(JNIEnv* env, jobject, jstring sessionPath) {
    if (g_report.isOpen()) {
        return JNI_TRUE;
    }
    const char* path = env->GetStringUTFChars(sessionPath, nullptr);
    if (path == nullptr) {
        return JNI_FALSE;
    }
    if (!g_report.open(path)) {
        LOGE("Failed to open %s: %s", path, strerror(errno));
    }
    env->ReleaseStringUTFChars(sessionPath, path);
    if (!g_report.isOpen()) {
        return JNI_FALSE;
    }

    g_exceptionGlobals = reinterpret_cast<decltype(g_exceptionGlobals)>(dlsym(g_mcpeHandle, "__cxa_get_globals_fast"));
    g_currentExceptionType = reinterpret_cast<decltype(g_currentExceptionType)>(
            dlsym(g_mcpeHandle, "__cxa_current_exception_type"));

    // A native bridge can hang in both of them
    g_callsGame = !runs_in_native_bridge();
    // Before Android 9 the handler of the system brings up its own crash dialog
    g_callsSystem = g_callsGame && android_get_device_api_level() >= __ANDROID_API_P__;

    struct sigaction action = {};
    action.sa_sigaction = handleSignal;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    // breakpad relies on no other crash interrupting its handler in the same thread
    for (int signal : kSignals) {
        sigaddset(&action.sa_mask, signal);
    }
    for (size_t i = 0; i < kSignalCount; ++i) {
        struct sigaction replaced = {};
        sigaction(kSignals[i], &action, &replaced);
        if (kSignals[i] == SIGSEGV && replaced.sa_sigaction != g_systemActions[i].sa_sigaction) {
            g_xhookAction = replaced;
        }
    }
    LOGD("Native crash handler initialized");
    return JNI_TRUE;
}
