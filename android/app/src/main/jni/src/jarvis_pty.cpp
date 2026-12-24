// Minimal POSIX PTY + execve JNI bridge for Jarvis Pi Coding Agent & Terminal.
//
// Security (Android 10-16 W^X): callers MUST pass executables directly from
// applicationInfo.nativeLibraryDir (e.g. libbusybox.so, libnode.so). Explicit
// argv[0] is preserved so BusyBox runs directly as "ash" without writing any
// executable wrapper scripts to writable /data/user/0/... paths.

#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pty.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include <string>
#include <vector>

#define JPTY_TAG "JarvisPty"
#define JPTY_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, JPTY_TAG, __VA_ARGS__)

static std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

static std::vector<std::string> jstringArrayToVec(JNIEnv* env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    jsize len = env->GetArrayLength(arr);
    out.reserve(len);
    for (jsize i = 0; i < len; ++i) {
        jstring item = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(jstringToStd(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return out;
}

static void throwIO(JNIEnv* env, const char* msg) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls) {
        env->ThrowNew(cls, msg);
    }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeSpawn(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jExecutable,
    jobjectArray jArgv,
    jobjectArray jEnvp,
    jstring jCwd,
    jint rows,
    jint cols
) {
    std::string executable = jstringToStd(env, jExecutable);
    std::string cwd = jstringToStd(env, jCwd);
    std::vector<std::string> args = jstringArrayToVec(env, jArgv);
    std::vector<std::string> envs = jstringArrayToVec(env, jEnvp);

    if (executable.empty()) {
        throwIO(env, "Executable path is empty");
        return nullptr;
    }

    int masterFd = -1;
    int slaveFd = -1;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = rows > 0 ? static_cast<unsigned short>(rows) : 24;
    ws.ws_col = cols > 0 ? static_cast<unsigned short>(cols) : 80;

    if (openpty(&masterFd, &slaveFd, nullptr, nullptr, &ws) != 0) {
        std::string err = std::string("openpty failed: ") + strerror(errno);
        throwIO(env, err.c_str());
        return nullptr;
    }

    // Ensure masterFd is non-inheritable by the child process.
    fcntl(masterFd, F_SETFD, FD_CLOEXEC);

    // Prepare C-string arrays BEFORE fork() so the child does zero heap allocations.
    std::vector<char*> argvPtrs;
    argvPtrs.reserve(args.size() + 2);
    if (args.empty()) {
        argvPtrs.push_back(const_cast<char*>(executable.c_str()));
    } else {
        for (auto& a : args) {
            argvPtrs.push_back(const_cast<char*>(a.c_str()));
        }
    }
    argvPtrs.push_back(nullptr);

    std::vector<char*> envpPtrs;
    envpPtrs.reserve(envs.size() + 1);
    for (auto& e : envs) {
        envpPtrs.push_back(const_cast<char*>(e.c_str()));
    }
    envpPtrs.push_back(nullptr);

    pid_t pid = fork();
    if (pid < 0) {
        int savedErr = errno;
        close(masterFd);
        close(slaveFd);
        std::string err = std::string("fork failed: ") + strerror(savedErr);
        throwIO(env, err.c_str());
        return nullptr;
    }

    if (pid == 0) {
        // Child process: detach into new session with slave PTY as controlling tty.
        setsid();
        ioctl(slaveFd, TIOCSCTTY, 0);
        dup2(slaveFd, STDIN_FILENO);
        dup2(slaveFd, STDOUT_FILENO);
        dup2(slaveFd, STDERR_FILENO);
        if (slaveFd > STDERR_FILENO) {
            close(slaveFd);
        }
        close(masterFd);

        // Reset signal handlers inherited from ART/JVM.
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        signal(SIGWINCH, SIG_DFL);

        if (!cwd.empty()) {
            if (chdir(cwd.c_str()) != 0) {
                // Non-fatal: continue in inherited cwd if target cannot be entered.
            }
        }

        execve(executable.c_str(), argvPtrs.data(), envpPtrs.data());
        // If execve returns, write error to stderr and exit 127 immediately.
        const char* prefix = "jarvis-pty execve failed: ";
        (void)!write(STDERR_FILENO, prefix, strlen(prefix));
        const char* em = strerror(errno);
        (void)!write(STDERR_FILENO, em, strlen(em));
        (void)!write(STDERR_FILENO, "\n", 1);
        _exit(127);
    }

    // Parent process.
    close(slaveFd);
    jint result[2] = {masterFd, static_cast<jint>(pid)};
    jintArray out = env->NewIntArray(2);
    if (out) {
        env->SetIntArrayRegion(out, 0, 2, result);
    }
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeRead(
    JNIEnv* env,
    jobject /* thiz */,
    jint fd,
    jint maxBytes
) {
    if (fd < 0 || maxBytes <= 0) {
        return nullptr;
    }
    std::vector<char> buf(static_cast<size_t>(maxBytes));
    ssize_t n;
    do {
        n = read(fd, buf.data(), buf.size());
    } while (n < 0 && errno == EINTR);

    if (n <= 0) {
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(n));
    if (out) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(n),
                                reinterpret_cast<const jbyte*>(buf.data()));
    }
    return out;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeWrite(
    JNIEnv* env,
    jobject /* thiz */,
    jint fd,
    jbyteArray jData
) {
    if (fd < 0 || !jData) {
        return -1;
    }
    jsize len = env->GetArrayLength(jData);
    if (len == 0) {
        return 0;
    }
    jbyte* ptr = env->GetByteArrayElements(jData, nullptr);
    if (!ptr) {
        return -1;
    }
    ssize_t total = 0;
    while (total < len) {
        ssize_t n = write(fd, ptr + total, static_cast<size_t>(len - total));
        if (n < 0) {
            if (errno == EINTR) continue;
            total = -1;
            break;
        }
        total += n;
    }
    env->ReleaseByteArrayElements(jData, ptr, JNI_ABORT);
    return static_cast<jint>(total);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeResize(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint fd,
    jint rows,
    jint cols
) {
    if (fd < 0) return JNI_FALSE;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = rows > 0 ? static_cast<unsigned short>(rows) : 24;
    ws.ws_col = cols > 0 ? static_cast<unsigned short>(cols) : 80;
    return ioctl(fd, TIOCSWINSZ, &ws) == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeWaitPid(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint pid,
    jboolean noHang
) {
    if (pid <= 0) return -1;
    int status = 0;
    pid_t rc = waitpid(pid, &status, noHang ? WNOHANG : 0);
    if (rc == 0) {
        return -999; // still running
    }
    if (rc < 0) {
        return -1;
    }
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    if (WIFSIGNALED(status)) {
        return -WTERMSIG(status);
    }
    return -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeKill(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint pid,
    jint sig
) {
    if (pid <= 0) return -1;
    int rc = kill(-pid, sig);
    if (rc != 0) {
        rc = kill(pid, sig);
    }
    return rc;
}

extern "C" JNIEXPORT void JNICALL
Java_com_pocketpal_pi_JarvisPty_nativeClose(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint fd
) {
    if (fd >= 0) {
        close(fd);
    }
}
