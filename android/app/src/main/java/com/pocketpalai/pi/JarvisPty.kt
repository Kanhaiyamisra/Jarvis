package com.pocketpal.pi

/**
 * JNI handle for `android/app/src/main/jni/src/jarvis_pty.cpp`, linked directly
 * into `libappmodules.so` (already loaded by SoLoader at startup).
 */
object JarvisPty {
  @JvmStatic
  external fun nativeSpawn(
    executable: String,
    argv: Array<String>,
    envp: Array<String>,
    cwd: String,
    rows: Int,
    cols: Int,
  ): IntArray

  @JvmStatic
  external fun nativeRead(fd: Int, maxBytes: Int): ByteArray?

  @JvmStatic
  external fun nativeWrite(fd: Int, data: ByteArray): Int

  @JvmStatic
  external fun nativeResize(fd: Int, rows: Int, cols: Int): Boolean

  @JvmStatic
  external fun nativeWaitPid(pid: Int, noHang: Boolean): Int

  @JvmStatic
  external fun nativeKill(pid: Int, sig: Int): Int

  @JvmStatic
  external fun nativeClose(fd: Int)
}
