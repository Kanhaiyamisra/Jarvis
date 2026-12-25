package com.pocketpal.crash

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.pocketpal.MainActivity
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Installs a lightweight uncaught-exception handler so startup or runtime crashes
 * save `filesDir/last_crash.txt` and surface a readable diagnostic screen instead
 * of silently closing with no message.
 */
object JarvisCrashHandler {
  const val EXTRA_CRASH_TEXT = "jarvis_crash_text"
  private const val CRASH_FILE = "last_crash.txt"

  @Volatile private var installed = false

  fun install(context: Context) {
    if (installed) return
    installed = true
    val appCtx = context.applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
      val text = format(thread, throwable)
      try {
        File(appCtx.filesDir, CRASH_FILE).writeText(text)
      } catch (_: Exception) {}
      try {
        val intent = Intent(appCtx, JarvisCrashActivity::class.java).apply {
          putExtra(EXTRA_CRASH_TEXT, text)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        appCtx.startActivity(intent)
      } catch (_: Exception) {
        previous?.uncaughtException(thread, throwable)
      }
      android.os.Process.killProcess(android.os.Process.myPid())
      System.exit(10)
    }
  }

  fun format(thread: Thread, throwable: Throwable): String {
    val sw = StringWriter()
    throwable.printStackTrace(PrintWriter(sw))
    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
    return "Jarvis v2.0.1 Crash Report\nTime: $ts\nThread: ${thread.name}\n" +
      "Error: ${throwable.javaClass.name}: ${throwable.message}\n\n$sw"
  }
}

class JarvisCrashActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val report = intent.getStringExtra(JarvisCrashHandler.EXTRA_CRASH_TEXT)
      ?: try {
        File(filesDir, "last_crash.txt").readText()
      } catch (_: Exception) {
        "Unknown crash (no saved report)."
      }

    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundColor(Color.parseColor("#0B1220"))
      setPadding(40, 88, 40, 48)
    }

    val title = TextView(this).apply {
      text = "Jarvis encountered an error"
      setTextColor(Color.parseColor("#F8FAFC"))
      textSize = 20f
      setTypeface(null, Typeface.BOLD)
    }
    root.addView(title)

    val subtitle = TextView(this).apply {
      text = "Copy the details below to report or debug this issue."
      setTextColor(Color.parseColor("#94A3B8"))
      textSize = 13f
      setPadding(0, 12, 0, 24)
    }
    root.addView(subtitle)

    val btnRow = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.START
    }
    val copyBtn = Button(this).apply {
      text = "Copy Log"
      setOnClickListener {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Jarvis Crash Log", report))
        Toast.makeText(this@JarvisCrashActivity, "Crash log copied", Toast.LENGTH_SHORT).show()
      }
    }
    val retryBtn = Button(this).apply {
      text = "Retry Launch"
      setOnClickListener {
        startActivity(
          Intent(this@JarvisCrashActivity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
          },
        )
        finish()
      }
    }
    btnRow.addView(copyBtn)
    btnRow.addView(retryBtn)
    root.addView(btnRow)

    val scroll = ScrollView(this).apply {
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        1f,
      ).apply { topMargin = 24 }
      setBackgroundColor(Color.parseColor("#111827"))
    }
    val logView = TextView(this).apply {
      text = report
      setTextColor(Color.parseColor("#E2E8F0"))
      typeface = Typeface.MONOSPACE
      textSize = 11f
      setPadding(24, 24, 24, 24)
      setTextIsSelectable(true)
    }
    scroll.addView(logView)
    root.addView(scroll)

    setContentView(root)
  }
}
