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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.RemoteConfig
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

    /**
     * True while the paste box has to stay open, even though another set is
     * still active. This is what the Clear button does: it removes the
     * cookies and opens the box again for a fresh set.
     */
    private var forcePasteBoxOpen: Boolean = false

    /** Target of the Clear dialog: the bundled default set. */
    private val BUILT_IN = "__built_in__"

    /** Target of the Clear dialog: every set at once. */
    private val ALL = "__all__"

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
        // The words and the parts of this screen come from the settings
        // file, so that they can be changed without a new APK.
        applyRemoteCookiesSettings()

        // The buttons at the bottom must stay above the navigation buttons
        // of the phone, otherwise they are half hidden and cannot be
        // pressed.
        val buttonBar = findViewById<LinearLayout>(R.id.cookieButtonBar)
        val basePadding = buttonBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(buttonBar) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, basePadding + bottom)
            insets
        }

        findViewById<ImageButton>(R.id.btnClose).setOnClickListener { finish() }

        val help = findViewById<TextView>(R.id.tvHelp)
        // The steps come from the settings file.
        val steps = RemoteConfig.cookiesSteps(this)
        help.text = if (steps.isNotEmpty()) steps.joinToString("\n") else buildString {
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
                Toast.makeText(
                    this,
                    RemoteConfig.dialogLabel(this, "paste_first") ?: "Paste cookies first",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            val name = etSetName.text.toString().trim()
            val result = CookieStore.saveCookies(this, text, name)
            Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            if (result.ok) {
                selectedSet = CookieStore.activeCustomNamePublic(this)
                // The name field is emptied, so the next set starts clean.
                etSetName.setText("")
                refreshStatus()
            }
        }

        btnClear.setOnClickListener {
            // The original behaviour of this button: it removes the cookies
            // that are in use and opens the paste box again, so a fresh set
            // can be pasted and saved.
            //
            // With several sets stored, the person is asked which one to
            // remove - "All" removes the built-in set and every custom set at
            // once, which is the same as the button used to do.
            val names = CookieStore.listCustomNames(this)
            val active = CookieStore.activeCustomNamePublic(this)
            // Every entry keeps the set it points at, so the choice can be
            // acted on without having to read the label again.
            val targets = mutableListOf<String>()
            val options = mutableListOf<String>()
            if (active.isNotEmpty()) {
                targets.add(active)
                options.add("\"$active\" (active)")
            }
            if (active.isEmpty()) {
                targets.add(BUILT_IN)
                options.add("Built-in cookies")
            }
            names.filter { it != active }.forEach {
                targets.add(it)
                options.add("\"$it\"")
            }
            targets.add(ALL)
            options.add("All cookies")

            if (options.size == 1) {
                applyClear(targets.first())
                return@setOnClickListener
            }

            AlertDialog.Builder(this)
                .setTitle(RemoteConfig.dialogLabel(this, "clear_cookies") ?: "Clear which cookies?")
                .setItems(options.toTypedArray()) { _, which -> applyClear(targets[which]) }
                .setNegativeButton(RemoteConfig.dialogLabel(this, "cancel") ?: "Cancel", null)
                .show()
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
     * Removes the chosen cookies and opens the paste box again.
     *
     * [target] is the name of a custom set, [BUILT_IN] for the bundled
     * default set or [ALL] for every set at once.
     */
    private fun applyClear(target: String) {
        when (target) {
            ALL -> {
                CookieStore.clearAllCookies(this)
                selectedSet = ""
                Toast.makeText(
                    this,
                    "All cookies cleared. Paste fresh cookies and tap Save to add them again.",
                    Toast.LENGTH_LONG
                ).show()
            }
            BUILT_IN -> {
                CookieStore.retireDefaultCookies(this)
                Toast.makeText(
                    this,
                    "Built-in cookies cleared. Paste fresh cookies and tap Save to add them again.",
                    Toast.LENGTH_LONG
                ).show()
            }
            else -> {
                CookieStore.deleteCustom(this, target)
                if (selectedSet == target) selectedSet = ""
                Toast.makeText(
                    this,
                    "\"$target\" cleared. Paste fresh cookies and tap Save to add them again.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        // The paste box opens again so a new set can be pasted and saved.
        etCookies.setText("")
        etSetName.setText("")
        // The paste box has to stay open even when another set (the built-in
        // one for example) is still active, so the refresh is told to keep it.
        forcePasteBoxOpen = true
        refreshStatus()
        // Make sure the box really has the focus, so the person can paste
        // straight away.
        etCookies.post { etCookies.requestFocus() }
    }

    /**
     * Rebuilds the whole screen: the badge, the list of stored sets, the state
     * of the built-in set and the paste box.
     */
    /**
     * Uses the parts and the words of this screen that come from the
     * settings file.
     */
    private fun applyRemoteCookiesSettings() {
        RemoteConfig.cookiesLabel(this, "title")?.let {
            findViewById<TextView>(R.id.tvTitle).text = it
        }
        RemoteConfig.cookiesLabel(this, "your_sets")?.let {
            findViewById<TextView>(R.id.tvYourSets).text = it
        }
        RemoteConfig.cookiesLabel(this, "how_to")?.let {
            findViewById<TextView>(R.id.tvHowTo).text = it
        }
        RemoteConfig.cookiesLabel(this, "no_custom_sets")?.let { tvNoCustomSets.text = it }
        RemoteConfig.cookiesLabel(this, "default_set")?.let { rbDefaultSet.text = it }
        RemoteConfig.cookiesLabel(this, "default_active")?.let { tvDefaultState.text = it }
        RemoteConfig.cookiesLabel(this, "restore_default")?.let { btnRestoreDefault.text = it }
        RemoteConfig.cookiesLabel(this, "remove_default")?.let { btnClearDefault.text = it }
        RemoteConfig.cookiesLabel(this, "save")?.let { btnSave.text = it }
        RemoteConfig.cookiesLabel(this, "clear")?.let { btnClear.text = it }
        RemoteConfig.cookiesLabel(this, "set_name_hint")?.let { etSetName.hint = it }
        RemoteConfig.cookiesLabel(this, "cookies_hint")?.let { etCookies.hint = it }
        RemoteConfig.cookiesLabel(this, "badge")?.let { tvCookieBadge.text = it }
        RemoteConfig.cookiesLabel(this, "added")?.let { tvCookieStatus.text = it }

        hideCookiePart("help", findViewById(R.id.tvHelp))
        hideCookiePart("badge", tvCookieBadge)
        hideCookiePart("sets", findViewById(R.id.cookieSetsContainer))
        hideCookiePart("default", findViewById(R.id.defaultSetRow))
        hideCookiePart("form", findViewById(R.id.cookieStatusContainer))
    }

    /** Hides a part of this screen when the settings file says so. */
    private fun hideCookiePart(key: String, view: View?) {
        if (view == null) return
        val wanted = RemoteConfig.cookiesPart(this, key) ?: return
        view.visibility = if (wanted) View.VISIBLE else View.GONE
    }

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
        // The paste box stays open when the Clear button was used, so a fresh
        // set can be pasted and saved right away.
        //
        // The panel is shown whenever cookies are in use - also for the built-in
        // set, which is what the screen looked like before the named sets
        // existed ("COOKIES ADDED" instead of the paste box).
        val cookiesInUse = active.isNotEmpty() || defaultHealth.usable
        if (cookiesInUse && !forcePasteBoxOpen) {
            val health = if (active.isNotEmpty()) CookieStore.customHealth(this, active) else defaultHealth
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
                if (active.isNotEmpty()) {
                    append("Using your set \"$active\"")
                    if (health.cookieCount > 0) append(" (${health.cookieCount} cookies)")
                    append(".\n")
                } else {
                    append("Built-in cookies are active for YouTube downloads")
                    if (health.cookieCount > 0) append(" (${health.cookieCount} cookies)")
                    append(".\n")
                }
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
            // their text isn't lost if they tap into it later. The built-in
            // set is never shown back - it is an internal fallback.
            if (active.isNotEmpty()) etCookies.setText(CookieStore.getCookies(this))
        } else {
            cookieStatusContainer.visibility = View.GONE
            etCookies.visibility = View.VISIBLE
        }
        // The flag is only needed for this one refresh.
        forcePasteBoxOpen = false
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
            setAllCaps(false)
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
