package com.asghar.downloader

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.asghar.downloader.utils.CookieStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The YouTube cookies screen.
 *
 * It shows every cookie set that is stored and lets the person pick which one
 * is used for the next download. The built-in set is listed as well, so it can
 * always be brought back after a custom set has been removed or has expired.
 */
class YouTubeCookiesActivity : AppCompatActivity() {

    private lateinit var etCookies: EditText
    private lateinit var etSetName: EditText
    private lateinit var btnSave: Button
    private lateinit var btnClear: Button
    private lateinit var btnRestoreDefault: Button
    private lateinit var btnClearDefault: Button
    private lateinit var cookieStatusContainer: LinearLayout
    private lateinit var tvCookieStatus: TextView
    private lateinit var tvCookieStatusSub: TextView
    private lateinit var tvCookieBadge: TextView
    private lateinit var tvDefaultState: TextView
    private lateinit var tvNoCustomSets: TextView
    private lateinit var cookieSetsContainer: LinearLayout
    private lateinit var rbDefaultSet: RadioButton

    /** The custom set whose radio button the person selected ("" = the built-in set). */
    private var selectedSet: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube_cookies)

        etCookies = findViewById(R.id.etCookies)
        etSetName = findViewById(R.id.etSetName)
        btnSave = findViewById(R.id.btnSave)
        btnClear = findViewById(R.id.btnClear)
        btnRestoreDefault = findViewById(R.id.btnRestoreDefault)
        btnClearDefault = findViewById(R.id.btnClearDefault)
        cookieStatusContainer = findViewById(R.id.cookieStatusContainer)
        tvCookieStatus = findViewById(R.id.tvCookieStatus)
        tvCookieStatusSub = findViewById(R.id.tvCookieStatusSub)
        tvCookieBadge = findViewById(R.id.tvCookieBadge)
        tvDefaultState = findViewById(R.id.tvDefaultState)
        tvNoCustomSets = findViewById(R.id.tvNoCustomSets)
        cookieSetsContainer = findViewById(R.id.cookieSetsContainer)
        rbDefaultSet = findViewById(R.id.rbDefaultSet)

        findViewById<ImageButton>(R.id.btnClose).setOnClickListener { finish() }

        val help = findViewById<TextView>(R.id.tvHelp)
        help.text = buildString {
            append("1. Open youtube.com in Chrome/Firefox on desktop\n")
            append("2. Install browser extension: \"EditThisCookie\" or \"Get cookies.txt\"\n")
            append("3. Go to youtube.com, log in, click the extension icon\n")
            append("4. Export as \"Netscape\" format\n")
            append("5. Give the set a name (e.g. \"VPN\") and tap Save\n")
            append("6. Export fresh cookies every few days - they expire")
        }

        selectedSet = CookieStore.activeCustomNamePublic(this)

        btnSave.setOnClickListener {
            val text = etCookies.text.toString()
            if (text.isBlank()) {
                Toast.makeText(this, "Paste cookies first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val name = etSetName.text.toString().trim()
            val result = CookieStore.saveCookies(this, text, name)
            Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            if (result.ok) {
                selectedSet = CookieStore.activeCustomNamePublic(this)
                refreshStatus()
            }
        }

        btnClear.setOnClickListener {
            if (selectedSet.isNotEmpty()) {
                CookieStore.deleteCustom(this, selectedSet)
                selectedSet = ""
                Toast.makeText(this, "Cookie set removed.", Toast.LENGTH_SHORT).show()
            } else {
                CookieStore.retireDefaultCookies(this)
                Toast.makeText(
                    this,
                    "Built-in cookies removed. You can restore them with \"Restore built-in\".",
                    Toast.LENGTH_LONG
                ).show()
            }
            etCookies.setText("")
            etSetName.setText("")
            refreshStatus()
        }

        btnRestoreDefault.setOnClickListener {
            val ok = CookieStore.restoreDefaultCookies(this)
            Toast.makeText(
                this,
                if (ok) "Built-in cookies restored." else "The built-in cookies could not be restored.",
                Toast.LENGTH_LONG
            ).show()
            refreshStatus()
        }

        btnClearDefault.setOnClickListener {
            CookieStore.retireDefaultCookies(this)
            Toast.makeText(this, "Built-in cookies removed.", Toast.LENGTH_SHORT).show()
            refreshStatus()
        }

        rbDefaultSet.setOnClickListener {
            selectSet("")
        }

        refreshStatus()
    }

    /** Switches the active cookie set and refreshes the screen. */
    private fun selectSet(name: String) {
        selectedSet = name
        if (name.isEmpty()) {
            CookieStore.useDefaultCookies(this)
        } else {
            CookieStore.selectCustom(this, name)
        }
        refreshStatus()
    }

    /**
     * Rebuilds the whole screen: the badge, the list of stored sets, the state
     * of the built-in set and the paste box.
     */
    private fun refreshStatus() {
        val active = CookieStore.activeCustomNamePublic(this)
        val names = CookieStore.listCustomNames(this)
        val defaultHealth = CookieStore.defaultHealth(this)

        // ---- list of the custom sets ----
        cookieSetsContainer.removeAllViews()
        tvNoCustomSets.visibility = if (names.isEmpty()) View.VISIBLE else View.GONE
        names.forEach { name ->
            cookieSetsContainer.addView(buildSetRow(name))
        }

        // ---- the built-in set row ----
        val defaultActive = active.isEmpty()
        rbDefaultSet.isChecked = defaultActive
        tvDefaultState.text = when {
            defaultActive && defaultHealth.usable -> "(active)"
            defaultActive && defaultHealth.expired -> "(active - expired)"
            defaultHealth.expired -> "(expired)"
            !defaultHealth.exists -> "(removed)"
            else -> ""
        }
        tvDefaultState.setTextColor(
            when {
                defaultHealth.expired -> 0xFFF59E0B.toInt()
                defaultHealth.exists -> 0xFF9CA3AF.toInt()
                else -> 0xFF6B7280.toInt()
            }
        )
        btnRestoreDefault.visibility = if (defaultHealth.exists) View.GONE else View.VISIBLE
        btnClearDefault.visibility = if (defaultHealth.exists) View.VISIBLE else View.GONE

        // ---- badge ----
        if (active.isNotEmpty()) {
            val health = CookieStore.customHealth(this, active)
            when {
                health.expired -> {
                    tvCookieBadge.text = "COOKIES EXPIRED⚠️"
                    tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
                }
                !health.signedIn -> {
                    tvCookieBadge.text = "COOKIES ADDED⚠️"
                    tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
                }
                else -> {
                    tvCookieBadge.text = "COOKIES ADDED✅"
                    tvCookieBadge.setTextColor(0xFF22C55E.toInt())
                }
            }
        } else if (defaultHealth.usable) {
            tvCookieBadge.text = "COOKIES ADDED✅"
            tvCookieBadge.setTextColor(0xFF22C55E.toInt())
        } else {
            tvCookieBadge.text = "NO COOKIES❌"
            tvCookieBadge.setTextColor(0xFFEF4444.toInt())
        }

        // ---- the paste box / status panel ----
        if (active.isNotEmpty()) {
            val health = CookieStore.customHealth(this, active)
            cookieStatusContainer.visibility = View.VISIBLE
            etCookies.visibility = View.GONE
            tvCookieStatus.text = when {
                health.expired -> "COOKIES EXPIRED⚠️"
                !health.signedIn -> "NOT SIGNED IN⚠️"
                else -> "COOKIES ADDED✅"
            }
            tvCookieStatus.setTextColor(
                when {
                    health.expired || !health.signedIn -> 0xFFF59E0B.toInt()
                    else -> 0xFF22C55E.toInt()
                }
            )
            tvCookieStatusSub.text = buildString {
                append("Using your set \"$active\"")
                if (health.cookieCount > 0) append(" (${health.cookieCount} cookies)")
                append(".\n")
                when {
                    health.expired -> append("These cookies have expired. Export a fresh set from a signed-in browser and save it again.")
                    !health.signedIn -> append("No sign-in cookie was found. Log in to YouTube before exporting, then save it again.")
                    health.signInExpiry > 0L -> {
                        val until = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                            .format(Date(health.signInExpiry * 1000L))
                        append("Valid until about $until. Export a fresh set before then.")
                    }
                    else -> append("YouTube downloads will use this set.")
                }
            }
            // Keep the box populated with whatever the person last saved, so
            // their text isn't lost if they tap into it later.
            etCookies.setText(CookieStore.getCookies(this))
        } else {
            cookieStatusContainer.visibility = View.GONE
            etCookies.visibility = View.VISIBLE
        }
    }

    /** One row in the list of stored cookie sets: a radio button, the state and a delete button. */
    private fun buildSetRow(name: String): View {
        val health = CookieStore.customHealth(this, name)
        val isActive = CookieStore.activeCustomNamePublic(this) == name

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 4, 0, 4)
        }

        val radio = RadioButton(this).apply {
            text = name
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            isChecked = isActive
            setOnClickListener { selectSet(name) }
        }
        row.addView(radio)

        val state = TextView(this).apply {
            text = when {
                health.expired -> "expired"
                !health.signedIn -> "not signed in"
                health.signInExpiry > 0L -> {
                    val until = SimpleDateFormat("dd MMM", Locale.getDefault())
                        .format(Date(health.signInExpiry * 1000L))
                    "until $until"
                }
                else -> "ready"
            }
            textSize = 11f
            setTextColor(
                when {
                    health.expired -> 0xFFF59E0B.toInt()
                    !health.signedIn -> 0xFFF59E0B.toInt()
                    else -> 0xFF9CA3AF.toInt()
                }
            )
        }
        row.addView(state, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val delete = Button(this).apply {
            text = "Remove"
            textAllCaps = false
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.pause_button_bg)
            setOnClickListener {
                CookieStore.deleteCustom(this@YouTubeCookiesActivity, name)
                if (selectedSet == name) selectedSet = ""
                Toast.makeText(this@YouTubeCookiesActivity, "\"$name\" removed.", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }
        row.addView(delete, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, 0) })

        return row
    }
}
