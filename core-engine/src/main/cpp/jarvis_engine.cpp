#include <jni.h>
#include <android/log.h>
#include <asm/hwcap.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <pty.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include <algorithm>
#include <sstream>
#include <string>
#include <vector>

#ifndef HWCAP_FPHP
#define HWCAP_FPHP (1UL << 9)
#endif
#ifndef HWCAP_ASIMDHP
#define HWCAP_ASIMDHP (1UL << 10)
#endif
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#ifndef HWCAP_SVE
#define HWCAP_SVE (1UL << 22)
#endif
#ifndef HWCAP2_SVE2
#define HWCAP2_SVE2 (1UL << 1)
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1UL << 13)
#endif
#ifndef HWCAP2_SME
#define HWCAP2_SME (1UL << 23)
#endif

namespace {

constexpr const char* kTag = "JarvisNativeEngine";

std::string jsonEscape(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (unsigned char c : in) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
                break;
        }
    }
    return out;
}

long readLongFromFile(const char* path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0L;
    char buf[64];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return 0L;
    buf[n] = '\0';
    return strtol(buf, nullptr, 10);
}

std::string buildHexMask(const std::vector<int>& indices) {
    if (indices.empty()) return "0x0";
    uint64_t mask = 0;
    for (int idx : indices) {
        if (idx >= 0 && idx < 63) {
            mask |= (1ULL << idx);
        }
    }
    char buf[32];
    snprintf(buf, sizeof(buf), "0x%llx", static_cast<unsigned long long>(mask));
    return std::string(buf);
}

std::string signalNameFor(int sig) {
    switch (sig) {
        case SIGHUP: return "SIGHUP";
        case SIGINT: return "SIGINT";
        case SIGQUIT: return "SIGQUIT";
        case SIGILL: return "SIGILL (Illegal CPU instruction)";
        case SIGABRT: return "SIGABRT (Abort / assertion)";
        case SIGBUS: return "SIGBUS";
        case SIGFPE: return "SIGFPE";
        case SIGKILL: return "SIGKILL (Out of memory / OS killed)";
        case SIGSEGV: return "SIGSEGV (Segmentation fault)";
        case SIGPIPE: return "SIGPIPE";
        case SIGTERM: return "SIGTERM";
        default: {
            char buf[32];
            snprintf(buf, sizeof(buf), "SIG%d", sig);
            return std::string(buf);
        }
    }
}

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

void closeIfValid(int fd) {
    if (fd >= 0) close(fd);
}

// Strict JSON sanitizer for small local LLM tool-call arguments (1.7B-4B).
// Strips markdown code fences, escapes raw control characters inside JSON strings,
// removes trailing commas before '}' / ']', and validates complete balanced structure.
std::string sanitizeAndValidateJson(const std::string& rawInput) {
    std::string s = rawInput;
    // Trim whitespace
    auto trimWs = [](std::string& str) {
        size_t a = 0;
        while (a < str.size() && (str[a] == ' ' || str[a] == '\t' || str[a] == '\n' || str[a] == '\r')) a++;
        size_t b = str.size();
        while (b > a && (str[b - 1] == ' ' || str[b - 1] == '\t' || str[b - 1] == '\n' || str[b - 1] == '\r')) b--;
        str = str.substr(a, b - a);
    };
    trimWs(s);
    if (s.empty()) return "";

    // Strip wrapping ```json ... ``` fences if present
    if (s.rfind("```", 0) == 0) {
        size_t firstNl = s.find('\n');
        if (firstNl != std::string::npos) {
            s = s.substr(firstNl + 1);
            size_t endFence = s.rfind("```");
            if (endFence != std::string::npos) {
                s = s.substr(0, endFence);
            }
            trimWs(s);
        }
    }

    // Extract outermost JSON object/array span if surrounded by prose
    size_t firstBrace = s.find('{');
    size_t firstBracket = s.find('[');
    size_t start = std::string::npos;
    if (firstBrace != std::string::npos && firstBracket != std::string::npos) {
        start = std::min(firstBrace, firstBracket);
    } else if (firstBrace != std::string::npos) {
        start = firstBrace;
    } else if (firstBracket != std::string::npos) {
        start = firstBracket;
    }
    if (start == std::string::npos) return "";
    s = s.substr(start);

    // Pass 1: escape raw control characters inside string literals and find matching close.
    std::string fixed;
    fixed.reserve(s.size() + 16);
    std::vector<char> stack;
    bool inString = false;
    bool escaped = false;
    bool complete = false;

    for (size_t i = 0; i < s.size(); ++i) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        if (inString) {
            if (escaped) {
                fixed += static_cast<char>(c);
                escaped = false;
            } else if (c == '\\') {
                fixed += '\\';
                escaped = true;
            } else if (c == '"') {
                fixed += '"';
                inString = false;
            } else if (c == '\n') {
                fixed += "\\n";
            } else if (c == '\r') {
                fixed += "\\r";
            } else if (c == '\t') {
                fixed += "\\t";
            } else if (c < 0x20) {
                char buf[8];
                snprintf(buf, sizeof(buf), "\\u%04x", c);
                fixed += buf;
            } else {
                fixed += static_cast<char>(c);
            }
        } else {
            if (c == '"') {
                fixed += '"';
                inString = true;
            } else if (c == '{' || c == '[') {
                stack.push_back(c == '{' ? '}' : ']');
                fixed += static_cast<char>(c);
            } else if (c == '}' || c == ']') {
                if (stack.empty() || stack.back() != static_cast<char>(c)) {
                    return "";
                }
                stack.pop_back();
                fixed += static_cast<char>(c);
                if (stack.empty()) {
                    complete = true;
                    break;
                }
            } else {
                fixed += static_cast<char>(c);
            }
        }
    }

    if (!complete || inString || !stack.empty()) return "";

    // Pass 2: remove trailing commas immediately before '}' or ']' outside strings.
    std::string cleaned;
    cleaned.reserve(fixed.size());
    inString = false;
    escaped = false;
    for (size_t i = 0; i < fixed.size(); ++i) {
        char c = fixed[i];
        if (inString) {
            cleaned += c;
            if (escaped) escaped = false;
            else if (c == '\\') escaped = true;
            else if (c == '"') inString = false;
        } else if (c == '"') {
            cleaned += c;
            inString = true;
        } else if (c == ',') {
            size_t j = i + 1;
            while (j < fixed.size() && (fixed[j] == ' ' || fixed[j] == '\t' || fixed[j] == '\n' || fixed[j] == '\r')) j++;
            if (j < fixed.size() && (fixed[j] == '}' || fixed[j] == ']')) {
                continue; // skip trailing comma
            }
            cleaned += c;
        } else {
            cleaned += c;
        }
    }
    return cleaned;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeDetectCpuInfo(
    JNIEnv* env, jobject /*thiz*/) {
    struct CorePair { int idx; long maxKhz; };
    std::vector<CorePair> cores;

    DIR* dir = opendir("/sys/devices/system/cpu");
    if (dir) {
        struct dirent* ent;
        while ((ent = readdir(dir)) != nullptr) {
            if (strncmp(ent->d_name, "cpu", 3) != 0) continue;
            const char* p = ent->d_name + 3;
            if (*p == '\0') continue;
            bool allDigits = true;
            for (const char* q = p; *q; ++q) {
                if (*q < '0' || *q > '9') { allDigits = false; break; }
            }
            if (!allDigits) continue;
            int idx = atoi(p);
            char freqPath[128];
            snprintf(freqPath, sizeof(freqPath), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", idx);
            long freq = readLongFromFile(freqPath);
            cores.push_back({idx, freq});
        }
        closedir(dir);
    }

    std::sort(cores.begin(), cores.end(), [](const CorePair& a, const CorePair& b) {
        return a.idx < b.idx;
    });

    long maxFreq = 0, minFreq = 0;
    for (size_t i = 0; i < cores.size(); ++i) {
        if (i == 0 || cores[i].maxKhz > maxFreq) maxFreq = cores[i].maxKhz;
        if (i == 0 || cores[i].maxKhz < minFreq) minFreq = cores[i].maxKhz;
    }

    std::vector<int> perfCores, effCores;
    if (!cores.empty() && maxFreq > 0 && maxFreq != minFreq) {
        long threshold = (maxFreq * 95L) / 100L;
        for (const auto& c : cores) {
            if (c.maxKhz >= threshold) perfCores.push_back(c.idx);
            else effCores.push_back(c.idx);
        }
    } else {
        for (const auto& c : cores) perfCores.push_back(c.idx);
    }

    // SM4450 scheduler: descending perf cores + eff cores
    std::sort(perfCores.rbegin(), perfCores.rend());
    std::sort(effCores.rbegin(), effCores.rend());
    std::vector<int> ordered;
    ordered.insert(ordered.end(), perfCores.begin(), perfCores.end());
    ordered.insert(ordered.end(), effCores.begin(), effCores.end());

    size_t decodeCount = cores.size() >= 6 ? 4 : std::min<size_t>(cores.size(), 4);
    size_t batchCount = cores.size() >= 8 ? 6 : cores.size();
    std::vector<int> decodeCores(ordered.begin(), ordered.begin() + std::min(decodeCount, ordered.size()));
    std::vector<int> batchCores(ordered.begin(), ordered.begin() + std::min(batchCount, ordered.size()));

    unsigned long hwcap = getauxval(AT_HWCAP);
    unsigned long hwcap2 = getauxval(AT_HWCAP2);
    bool hasFp16 = (hwcap & HWCAP_FPHP) && (hwcap & HWCAP_ASIMDHP);
    bool hasDotprod = (hwcap & HWCAP_ASIMDDP) != 0;
    bool hasSve = (hwcap & HWCAP_SVE) != 0;
    bool hasSve2 = (hwcap2 & HWCAP2_SVE2) != 0;
    bool hasI8mm = (hwcap2 & HWCAP2_I8MM) != 0;
    bool hasSme = (hwcap2 & HWCAP2_SME) != 0;

    std::ostringstream oss;
    oss << "{";
    oss << "\"coreCount\":" << cores.size() << ",";
    oss << "\"hasFp16\":" << (hasFp16 ? "true" : "false") << ",";
    oss << "\"hasDotprod\":" << (hasDotprod ? "true" : "false") << ",";
    oss << "\"hasI8mm\":" << (hasI8mm ? "true" : "false") << ",";
    oss << "\"hasSve\":" << (hasSve ? "true" : "false") << ",";
    oss << "\"hasSve2\":" << (hasSve2 ? "true" : "false") << ",";
    oss << "\"hasSme\":" << (hasSme ? "true" : "false") << ",";
    oss << "\"perfCores\":[";
    for (size_t i = 0; i < perfCores.size(); ++i) {
        if (i > 0) oss << ",";
        oss << perfCores[i];
    }
    oss << "],\"effCores\":[";
    for (size_t i = 0; i < effCores.size(); ++i) {
        if (i > 0) oss << ",";
        oss << effCores[i];
    }
    oss << "],\"decodeMaskHex\":\"" << buildHexMask(decodeCores) << "\",";
    oss << "\"batchMaskHex\":\"" << buildHexMask(batchCores) << "\",";
    oss << "\"isaSummary\":\"armv8.2-a";
    if (hasFp16) oss << "+fp16";
    if (hasDotprod) oss << "+dotprod";
    if (hasI8mm) oss << "+i8mm";
    if (hasSve) oss << "+sve";
    if (hasSme) oss << "+sme";
    oss << "\"}";

    return env->NewStringUTF(oss.str().c_str());
}

/**
 * Spawns an executable with EXPLICIT argv[0] (fixing BusyBox `libbusybox.so: applet not found`
 * at the syscall level!) and optional Linux PTY (`openpty`) for authentic interactive Pi TUI.
 *
 * Returns jintArray[4]: { pid, masterOrStdoutFd, stdinFdOrNeg, stderrFdOrNeg }.
 */
JNIEXPORT jintArray JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeSpawnProcess(
    JNIEnv* env, jobject /*thiz*/,
    jstring jExecPath, jstring jArgv0,
    jobjectArray jArgs, jobjectArray jEnv,
    jstring jCwd, jboolean usePty,
    jint rows, jint cols, jint nicePriority) {

    std::string execPath = jstringToStd(env, jExecPath);
    std::string argv0 = jstringToStd(env, jArgv0);
    std::string cwd = jstringToStd(env, jCwd);

    std::vector<std::string> argStrings;
    argStrings.push_back(argv0.empty() ? execPath : argv0);
    if (jArgs) {
        jsize len = env->GetArrayLength(jArgs);
        for (jsize i = 0; i < len; ++i) {
            auto item = static_cast<jstring>(env->GetObjectArrayElement(jArgs, i));
            argStrings.push_back(jstringToStd(env, item));
            env->DeleteLocalRef(item);
        }
    }

    std::vector<std::string> envStrings;
    if (jEnv) {
        jsize len = env->GetArrayLength(jEnv);
        for (jsize i = 0; i < len; ++i) {
            auto item = static_cast<jstring>(env->GetObjectArrayElement(jEnv, i));
            envStrings.push_back(jstringToStd(env, item));
            env->DeleteLocalRef(item);
        }
    }

    std::vector<char*> argvPtrs;
    argvPtrs.reserve(argStrings.size() + 1);
    for (auto& s : argStrings) argvPtrs.push_back(const_cast<char*>(s.c_str()));
    argvPtrs.push_back(nullptr);

    std::vector<char*> envPtrs;
    envPtrs.reserve(envStrings.size() + 1);
    for (auto& s : envStrings) envPtrs.push_back(const_cast<char*>(s.c_str()));
    envPtrs.push_back(nullptr);

    int masterFd = -1, slaveFd = -1;
    int inPipe[2] = {-1, -1};
    int outPipe[2] = {-1, -1};
    int errPipe[2] = {-1, -1};

    if (usePty) {
        struct winsize ws {};
        ws.ws_row = static_cast<unsigned short>(std::max(10, static_cast<int>(rows)));
        ws.ws_col = static_cast<unsigned short>(std::max(20, static_cast<int>(cols)));
        if (openpty(&masterFd, &slaveFd, nullptr, nullptr, &ws) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "openpty failed: %s", strerror(errno));
            return nullptr;
        }
        fcntl(masterFd, F_SETFD, FD_CLOEXEC);
        fcntl(slaveFd, F_SETFD, FD_CLOEXEC);
    } else {
        if (pipe2(inPipe, O_CLOEXEC) != 0 || pipe2(outPipe, O_CLOEXEC) != 0 || pipe2(errPipe, O_CLOEXEC) != 0) {
            closeIfValid(inPipe[0]); closeIfValid(inPipe[1]);
            closeIfValid(outPipe[0]); closeIfValid(outPipe[1]);
            closeIfValid(errPipe[0]); closeIfValid(errPipe[1]);
            return nullptr;
        }
    }

    pid_t pid = fork();
    if (pid < 0) {
        closeIfValid(masterFd); closeIfValid(slaveFd);
        closeIfValid(inPipe[0]); closeIfValid(inPipe[1]);
        closeIfValid(outPipe[0]); closeIfValid(outPipe[1]);
        closeIfValid(errPipe[0]); closeIfValid(errPipe[1]);
        return nullptr;
    }

    if (pid == 0) {
        // Child process
        setsid();
        if (usePty) {
            ioctl(slaveFd, TIOCSCTTY, 0);
            dup2(slaveFd, STDIN_FILENO);
            dup2(slaveFd, STDOUT_FILENO);
            dup2(slaveFd, STDERR_FILENO);
            closeIfValid(masterFd);
            closeIfValid(slaveFd);
        } else {
            dup2(inPipe[0], STDIN_FILENO);
            dup2(outPipe[1], STDOUT_FILENO);
            dup2(errPipe[1], STDERR_FILENO);
            closeIfValid(inPipe[0]); closeIfValid(inPipe[1]);
            closeIfValid(outPipe[0]); closeIfValid(outPipe[1]);
            closeIfValid(errPipe[0]); closeIfValid(errPipe[1]);
        }

        if (nicePriority != 0) {
            setpriority(PRIO_PROCESS, 0, static_cast<int>(nicePriority));
        }

        if (!cwd.empty()) {
            if (chdir(cwd.c_str()) != 0) {
                // ignore non-fatal chdir failure; caller validates dir
            }
        }

        // Unblock inherited signals
        sigset_t empty;
        sigemptyset(&empty);
        sigprocmask(SIG_SETMASK, &empty, nullptr);

        execve(execPath.c_str(), argvPtrs.data(), envPtrs.data());
        int err = errno;
        char msg[256];
        int n = snprintf(msg, sizeof(msg), "execve(%s, argv0=%s) failed: %s (errno=%d)\n",
                         execPath.c_str(), argvPtrs[0], strerror(err), err);
        if (n > 0) {
            ssize_t ignored = write(STDERR_FILENO, msg, static_cast<size_t>(n));
            (void)ignored;
        }
        _exit(127);
    }

    jint result[4];
    if (usePty) {
        closeIfValid(slaveFd);
        result[0] = static_cast<jint>(pid);
        result[1] = static_cast<jint>(masterFd);
        result[2] = -1;
        result[3] = -1;
    } else {
        closeIfValid(inPipe[0]);
        closeIfValid(outPipe[1]);
        closeIfValid(errPipe[1]);
        result[0] = static_cast<jint>(pid);
        result[1] = static_cast<jint>(outPipe[0]);
        result[2] = static_cast<jint>(inPipe[1]);
        result[3] = static_cast<jint>(errPipe[0]);
    }

    jintArray arr = env->NewIntArray(4);
    env->SetIntArrayRegion(arr, 0, 4, result);
    return arr;
}

JNIEXPORT jint JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeReadFd(
    JNIEnv* env, jobject /*thiz*/, jint fd, jbyteArray buffer, jint maxBytes) {
    if (fd < 0 || !buffer || maxBytes <= 0) return -1;
    jsize bufLen = env->GetArrayLength(buffer);
    size_t toRead = static_cast<size_t>(std::min<jint>(maxBytes, bufLen));
    jbyte* ptr = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(buffer, nullptr));
    if (!ptr) return -1;
    ssize_t n;
    do {
        n = read(fd, ptr, toRead);
    } while (n < 0 && errno == EINTR);
    env->ReleasePrimitiveArrayCritical(buffer, ptr, 0);
    if (n == 0) return 0; // EOF
    if (n < 0) return -errno;
    return static_cast<jint>(n);
}

JNIEXPORT jint JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeWriteFd(
    JNIEnv* env, jobject /*thiz*/, jint fd, jbyteArray data, jint length) {
    if (fd < 0 || !data || length <= 0) return -1;
    jsize arrLen = env->GetArrayLength(data);
    size_t remaining = static_cast<size_t>(std::min<jint>(length, arrLen));
    jbyte* ptr = env->GetByteArrayElements(data, nullptr);
    if (!ptr) return -1;
    size_t written = 0;
    while (written < remaining) {
        ssize_t n = write(fd, ptr + written, remaining - written);
        if (n < 0) {
            if (errno == EINTR) continue;
            int err = errno;
            env->ReleaseByteArrayElements(data, ptr, JNI_ABORT);
            return -err;
        }
        written += static_cast<size_t>(n);
    }
    env->ReleaseByteArrayElements(data, ptr, JNI_ABORT);
    return static_cast<jint>(written);
}

JNIEXPORT void JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeCloseFd(
    JNIEnv* /*env*/, jobject /*thiz*/, jint fd) {
    closeIfValid(fd);
}

JNIEXPORT jboolean JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeSetPtySize(
    JNIEnv* /*env*/, jobject /*thiz*/, jint masterFd, jint rows, jint cols) {
    if (masterFd < 0 || rows <= 0 || cols <= 0) return JNI_FALSE;
    struct winsize ws {};
    ws.ws_row = static_cast<unsigned short>(rows);
    ws.ws_col = static_cast<unsigned short>(cols);
    return ioctl(masterFd, TIOCSWINSZ, &ws) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeSendSignal(
    JNIEnv* /*env*/, jobject /*thiz*/, jint pid, jint sig) {
    if (pid <= 0) return JNI_FALSE;
    // Send to process group first for clean tree teardown, fallback to single PID.
    if (kill(-static_cast<pid_t>(pid), static_cast<int>(sig)) == 0) return JNI_TRUE;
    return kill(static_cast<pid_t>(pid), static_cast<int>(sig)) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeWaitPid(
    JNIEnv* env, jobject /*thiz*/, jint pid, jboolean noHang) {
    if (pid <= 0) {
        return env->NewStringUTF("{\"state\":\"error\",\"exitCode\":-1,\"signal\":0,\"signalName\":\"\"}");
    }
    int status = 0;
    int opts = noHang ? WNOHANG : 0;
    pid_t res;
    do {
        res = waitpid(static_cast<pid_t>(pid), &status, opts);
    } while (res < 0 && errno == EINTR);

    std::ostringstream oss;
    if (res == 0) {
        oss << "{\"state\":\"running\",\"exitCode\":0,\"signal\":0,\"signalName\":\"\"}";
    } else if (res < 0) {
        oss << "{\"state\":\"gone\",\"exitCode\":-1,\"signal\":0,\"signalName\":\"\"}";
    } else if (WIFEXITED(status)) {
        int code = WEXITSTATUS(status);
        oss << "{\"state\":\"exited\",\"exitCode\":" << code << ",\"signal\":0,\"signalName\":\"\"}";
    } else if (WIFSIGNALED(status)) {
        int sig = WTERMSIG(status);
        oss << "{\"state\":\"signaled\",\"exitCode\":" << (128 + sig)
            << ",\"signal\":" << sig
            << ",\"signalName\":\"" << jsonEscape(signalNameFor(sig)) << "\"}";
    } else {
        oss << "{\"state\":\"unknown\",\"exitCode\":-1,\"signal\":0,\"signalName\":\"\"}";
    }
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jlong JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeGetProcessRssMb(
    JNIEnv* /*env*/, jobject /*thiz*/, jint pid) {
    if (pid <= 0) return 0L;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/status", static_cast<int>(pid));
    FILE* fp = fopen(path, "re");
    if (!fp) return 0L;
    char line[256];
    long rssKb = 0L;
    while (fgets(line, sizeof(line), fp)) {
        if (strncmp(line, "VmRSS:", 6) == 0) {
            rssKb = strtol(line + 6, nullptr, 10);
            break;
        }
    }
    fclose(fp);
    return rssKb / 1024L;
}

JNIEXPORT jstring JNICALL
Java_io_github_kanhaiyamisra_jarvis_engine_JarvisNativeEngine_nativeSanitizeToolCallJson(
    JNIEnv* env, jobject /*thiz*/, jstring jRaw) {
    std::string raw = jstringToStd(env, jRaw);
    std::string clean = sanitizeAndValidateJson(raw);
    return env->NewStringUTF(clean.c_str());
}

} // extern "C"
