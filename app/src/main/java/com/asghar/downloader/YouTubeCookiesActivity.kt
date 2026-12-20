package com.asghar.downloader

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.asghar.downloader.utils.CookieState
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.YoutubeCookieFormat
import com.asghar.downloader.utils.YoutubeCookieVerification
import com.asghar.downloader.utils.isVpnActive
import com.asghar.downloader.utils.LiveTextStyler
import com.asghar.downloader.utils.RemoteConfig
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The YouTube cookies screen.
 *
 * It shows every cookie set that is stored and lets the person pick which one
 * is used for the next download. The built-in set is listed as well, so it can
 * always be brought back after a custom set has been removed or has expired.
 */
class YouTubeCookiesActivity : AppCompatActivity() {
    private val liveTextStyler = LiveTextStyler()

    private lateinit var etCookies: EditText
    private lateinit var etSetName: EditText
    private lateinit var btnSave: Button
    private lateinit var btnImport: Button
    private lateinit var btnPaste: Button
    private lateinit var btnVerify: Button
    private lateinit var tvCookieError: TextView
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
    private var verificationMessage: String = ""
    private var verificationGeneration = 0
    private var verifying = false

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri)
    }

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
        btnImport = findViewById(R.id.btnImport)
        btnPaste = findViewById(R.id.btnPaste)
        btnVerify = findViewById(R.id.btnVerify)
        tvCookieError = findViewById(R.id.tvCookieError)
        etCookies.transformationMethod = PasswordTransformationMethod.getInstance()
        etCookies.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!s.isNullOrBlank()) tvCookieError.visibility = View.GONE
            }
        })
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
        val steps = RemoteConfig.cookiesSteps(this).map { step ->
            if (step.contains("import the file or paste it, then tap Save", true))
                "5. Give the set a name (optional). Import file saves immediately; for pasted cookies, tap Save."
            else step
        }
        help.text = if (steps.isNotEmpty()) steps.joinToString("\n") else buildString {
            append("1. Open youtube.com in Chrome/Firefox on desktop\n")
            append("2. Install browser extension: \"EditThisCookie\" or \"Get cookies.txt\"\n")
            append("3. Go to youtube.com, log in, click the extension icon\n")
            append("4. Export as \"Netscape\" format\n")
            append("5. Give the set a name (optional). Import file saves immediately; for pasted cookies, tap Save.\n")
            append("6. The cookie expiry is set by the browser; a new export from the same session can have the same date.")
        }

        selectedSet = CookieStore.activeCustomNamePublic(this)

        btnSave.setOnClickListener {
            val draft = etCookies.text?.toString().orEmpty()
            if (draft.isBlank()) {
                val active = CookieStore.activeCustomNamePublic(this)
                val stored = if (active.isNotEmpty()) CookieStore.customHealth(this, active).usable
                    else CookieStore.defaultHealth(this).usable
                if (stored) {
                    tvCookieError.visibility = View.GONE
                    Toast.makeText(this, RemoteConfig.uiText(this, "Cookies are already saved. Import a file or paste new cookies to replace them."), Toast.LENGTH_LONG).show()
                } else {
                    showCookieError("Paste the full Netscape cookies.txt export or tap Import file first.")
                }
                return@setOnClickListener
            }
            val result = CookieStore.saveCookies(this, draft, etSetName.text.toString().trim())
            handleSave(result)
        }

        btnImport.setOnClickListener {
            tvCookieError.visibility = View.GONE
            importLauncher.launch(arrayOf("*/*"))
        }
        btnPaste.setOnClickListener {
            tvCookieError.visibility = View.GONE
            forcePasteBoxOpen = true
            refreshStatus()
            etCookies.post { etCookies.requestFocus() }
        }
        btnVerify.setOnClickListener { verifyCookies(manual = true) }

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
                options.add(RemoteConfig.cookiesLabel(this, "default_set") ?: "Built-in cookies")
            }
            names.filter { it != active }.forEach {
                targets.add(it)
                options.add("\"$it\"")
            }
            targets.add(ALL)
            options.add(RemoteConfig.uiText(this, "All cookies"))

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
                if (ok) RemoteConfig.uiText(this, "Built-in cookies restored.") else RemoteConfig.uiText(this, "The built-in cookies could not be restored."),
                Toast.LENGTH_LONG
            ).show()
            refreshStatus()
        }

        btnClearDefault.setOnClickListener {
            CookieStore.retireDefaultCookies(this)
            Toast.makeText(this, RemoteConfig.uiText(this, "Built-in cookies disabled."), Toast.LENGTH_SHORT).show()
            refreshStatus()
        }

        rbDefaultSet.setOnClickListener {
            selectSet("")
        }

        refreshStatus()
    }

    private val remoteSettingsListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                applyRemoteCookiesSettings()
                refreshStatus()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RemoteConfig.addSettingsListener(remoteSettingsListener)
        applyRemoteCookiesSettings()
    }

    override fun onStop() {
        RemoteConfig.removeSettingsListener(remoteSettingsListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    /** Switches the active cookie set and refreshes the screen. */
    private fun selectSet(name: String) {
        selectedSet = name
        verificationGeneration++
        verifying = false
        verificationMessage = ""
        tvCookieError.visibility = View.GONE
        forcePasteBoxOpen = etCookies.text?.isNotBlank() == true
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
        verificationGeneration++
        verifying = false
        verificationMessage = ""
        tvCookieError.visibility = View.GONE
        when (target) {
            ALL -> {
                CookieStore.clearAllCookies(this)
                selectedSet = ""
                Toast.makeText(
                    this,
                    RemoteConfig.uiText(this, "All cookies cleared. Paste fresh cookies and tap Save to add them again."),
                    Toast.LENGTH_LONG
                ).show()
            }
            BUILT_IN -> {
                CookieStore.retireDefaultCookies(this)
                Toast.makeText(
                    this,
                    RemoteConfig.uiText(this, "Built-in cookies cleared. Paste fresh cookies and tap Save to add them again."),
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
        RemoteConfig.cookiesLabel(this, "vpn_explanation")?.let { findViewById<TextView>(R.id.tvVpnExplanation).text = it }
        RemoteConfig.cookiesLabel(this, "import_explanation")?.let { findViewById<TextView>(R.id.tvImportExplanation).text = it }
        RemoteConfig.cookiesLabel(this, "verify")?.let { btnVerify.text = it }
        RemoteConfig.cookiesLabel(this, "save")?.let { btnSave.text = it }
        RemoteConfig.cookiesLabel(this, "import")?.let { btnImport.text = it }
        RemoteConfig.cookiesLabel(this, "paste")?.let { btnPaste.text = it }
        RemoteConfig.cookiesLabel(this, "clear")?.let { btnClear.text = it }
        RemoteConfig.cookiesLabel(this, "set_name_hint")?.let { etSetName.hint = it }
        RemoteConfig.cookiesLabel(this, "cookies_hint")?.takeUnless {
            it.contains("VISITOR_INFO1_LIVE") && it.contains("1234567890")
        }?.let { etCookies.hint = it }
        RemoteConfig.cookiesLabel(this, "badge")?.let { tvCookieBadge.text = it }
        RemoteConfig.cookiesLabel(this, "added")?.let { tvCookieStatus.text = it }
        val styled = listOf(
            "title" to findViewById<TextView>(R.id.tvTitle),
            "vpn_explanation" to findViewById<TextView>(R.id.tvVpnExplanation),
            "import_explanation" to findViewById<TextView>(R.id.tvImportExplanation),
            "your_sets" to findViewById<TextView>(R.id.tvYourSets),
            "how_to" to findViewById<TextView>(R.id.tvHowTo),
            "set_name_hint" to etSetName, "cookies_hint" to etCookies, "default_set" to rbDefaultSet,
            "no_custom_sets" to tvNoCustomSets, "restore_default" to btnRestoreDefault,
            "remove_default" to btnClearDefault, "verify" to btnVerify,
            "save" to btnSave, "import" to btnImport, "paste" to btnPaste, "clear" to btnClear
        )
        for ((key, view) in styled) liveTextStyler.apply(view, RemoteConfig.textStyle(this, "cookies", key))
        // These texts depend on actual cookie health; remote settings change only their layout.
        liveTextStyler.apply(tvCookieBadge, RemoteConfig.dynamicStyle(this, "cookie_page_badge"))
        liveTextStyler.apply(tvDefaultState, RemoteConfig.dynamicStyle(this, "cookie_page_default_state"))
        liveTextStyler.apply(tvCookieStatus, RemoteConfig.dynamicStyle(this, "cookie_page_status"))
        liveTextStyler.apply(tvCookieStatusSub, RemoteConfig.dynamicStyle(this, "cookie_page_status_detail"))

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
        val vpn = isVpnActive(this)
        btnVerify.isEnabled = vpn && !verifying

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
            defaultActive && defaultHealth.usable -> "(selected)"
            defaultActive && defaultHealth.expired -> "(selected - expired)"
            defaultHealth.expired -> "(expired)"
            !defaultHealth.exists && !CookieStore.isDefaultRetired(this) -> "(not bundled)"
            !defaultHealth.exists -> "(removed)"
            !defaultHealth.usable -> "(needs refresh)"
            else -> ""
        }
        tvDefaultState.setTextColor(
            when {
                defaultHealth.expired || (defaultHealth.exists && !defaultHealth.usable) -> 0xFFF59E0B.toInt()
                defaultHealth.exists -> 0xFF9CA3AF.toInt()
                else -> 0xFF6B7280.toInt()
            }
        )
        btnRestoreDefault.visibility = if (defaultHealth.exists || !CookieStore.isDefaultRetired(this)) View.GONE else View.VISIBLE
        btnClearDefault.visibility = if (defaultHealth.exists) View.VISIBLE else View.GONE

        // ---- badge ----
        if (!vpn && (active.isNotEmpty() || defaultHealth.usable)) {
            tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES SAVED (VPN OFF)")
            tvCookieBadge.setTextColor(0xFFB9A5F4.toInt())
        } else if (active.isNotEmpty()) {
            val health = CookieStore.customHealth(this, active)
            when {
                health.expired -> {
                    tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES EXPIRED⚠️")
                    tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
                }
                !health.usable -> {
                    tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES NEED REFRESH⚠️")
                    tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
                }
                !health.signedIn -> {
                    tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES ADDED⚠️")
                    tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
                }
                else -> {
                    tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES ADDED✅")
                    tvCookieBadge.setTextColor(0xFF22C55E.toInt())
                }
            }
        } else if (defaultHealth.usable && !defaultHealth.signedIn) {
            tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES ADDED⚠️")
            tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
        } else if (defaultHealth.usable) {
            tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES ADDED✅")
            tvCookieBadge.setTextColor(0xFF22C55E.toInt())
        } else if (defaultHealth.expired) {
            tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES EXPIRED⚠️")
            tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
        } else if (defaultHealth.exists) {
            tvCookieBadge.text = RemoteConfig.uiText(this, "COOKIES NEED REFRESH⚠️")
            tvCookieBadge.setTextColor(0xFFF59E0B.toInt())
        } else {
            tvCookieBadge.text = RemoteConfig.uiText(this, "NO COOKIES❌")
            tvCookieBadge.setTextColor(0xFFEF4444.toInt())
        }

        // ---- the paste box / status panel ----
        // Keep an explicitly opened box or an unsaved draft visible across verification
        // callbacks. Only a successful save or an explicit selection closes it.
        // The panel is shown whenever cookies are in use and there is no draft.
        val cookiesInUse = active.isNotEmpty() || defaultHealth.usable
        if (cookiesInUse && !forcePasteBoxOpen && etCookies.text.isNullOrBlank()) {
            val health = if (active.isNotEmpty()) CookieStore.customHealth(this, active) else defaultHealth
            cookieStatusContainer.visibility = View.VISIBLE
            etCookies.visibility = View.GONE
            tvCookieStatus.text = when {
                !vpn -> RemoteConfig.uiText(this, "COOKIES SAVED (VPN OFF)")
                health.expired -> RemoteConfig.uiText(this, "COOKIES EXPIRED⚠️")
                !health.usable -> RemoteConfig.uiText(this, "COOKIES NEED REFRESH⚠️")
                !health.signedIn -> RemoteConfig.uiText(this, "NOT SIGNED IN⚠️")
                else -> RemoteConfig.uiText(this, "COOKIES ADDED✅")
            }
            tvCookieStatus.setTextColor(
                when {
                    !vpn -> 0xFFB9A5F4.toInt()
                    health.expired || !health.usable || !health.signedIn -> 0xFFF59E0B.toInt()
                    else -> 0xFF22C55E.toInt()
                }
            )
            tvCookieStatusSub.text = buildString {
                if (isVpnActive(this@YouTubeCookiesActivity)) append("VPN connected: selected cookies are tried for up to 45 seconds; anonymous fallback is available afterward. Verify checks playable video formats.\n")
                else append("VPN off: fast direct downloads use no cookies. Saved sets are used only with a VPN.\n")
                if (active.isNotEmpty()) append("Selected set: \"$active\".\n")
                else append("Built-in cookies are selected for VPN downloads.\n")
                if (health.cookieCount > 0) append("${health.cookieCount} YouTube/Google cookies.\n")
                if (active.isNotEmpty() && health.savedAt > 0L) {
                    append("Saved: ${YoutubeCookieFormat.formatExpiry(health.savedAt / 1000L)}.\n")
                }
                when {
                    !health.usable -> append(health.problem)
                    !health.signedIn -> append("No complete sign-in cookie pair was found. Log in to YouTube before exporting.")
                    health.signInExpiry > 0L -> append("Earliest login expiry: ${YoutubeCookieFormat.formatExpiry(health.signInExpiry)}.")
                    else -> append("Earliest login expiry: not available.")
                }
                if (health.fingerprint.isNotBlank()) append("\nExport ID: ${health.fingerprint}.")
                if (verificationMessage.isNotBlank()) append("\n$verificationMessage")
            }
            // Stored values are never displayed again; a successful save clears the paste field.
        } else {
            cookieStatusContainer.visibility = View.GONE
            etCookies.visibility = View.VISIBLE
        }
    }

    private fun importFile(uri: Uri) {
        val text = try {
            val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("missing")
            input.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                var emptyReads = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read == 0) {
                        if (++emptyReads >= 3) throw IllegalStateException("unreadable")
                        continue
                    }
                    emptyReads = 0
                    total += read
                    if (total > 2 * 1024 * 1024) throw IllegalStateException("large")
                    output.write(buffer, 0, read)
                }
                if (total == 0) {
                    val declaredSize = runCatching {
                        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                        } ?: 0L
                    }.getOrDefault(0L)
                    if (declaredSize > 0L) throw IllegalStateException("unreadable")
                }
                output.toString(Charsets.UTF_8.name())
            }
        } catch (e: Exception) {
            val message = when (e.message) {
                "large" -> "Invalid cookie format. The cookie file is too large."
                "unreadable" -> "The cookie file could not be read completely. Download it to the phone and import again."
                else -> "The cookie file could not be read. Choose a Netscape cookies.txt file and try again."
            }
            showCookieError(message)
            return
        }
        handleSave(CookieStore.saveCookies(this, text, etSetName.text.toString().trim()))
    }

    private fun showCookieError(message: String) {
        tvCookieError.text = message
        tvCookieError.visibility = View.VISIBLE
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun handleSave(result: CookieStore.SaveResult) {
        if (!result.ok) {
            showCookieError(result.message)
            return
        }
        tvCookieError.visibility = View.GONE
        Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
        selectedSet = CookieStore.activeCustomNamePublic(this)
        etSetName.setText("")
        etCookies.setText("")
        forcePasteBoxOpen = false
        verificationMessage = ""
        verificationGeneration++
        verifying = false
        refreshStatus()
        if (YoutubeCookieVerification.hasLastFailure() && isVpnActive(this)) verifyCookies(manual = false)
    }

    private fun verifyCookies(manual: Boolean) {
        if (verifying) return
        val generation = ++verificationGeneration
        verificationMessage = "Verifying cookies…"
        verifying = true
        refreshStatus()
        val callback: (Boolean, String) -> Unit = { _, message ->
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != verificationGeneration) return@runOnUiThread
                verifying = false
                verificationMessage = message
                refreshStatus()
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        val started = if (manual) YoutubeCookieVerification.verifySelected(this, callback)
            else YoutubeCookieVerification.verifyLastFailure(this, callback)
        if (!started) {
            verifying = false
            verificationMessage = ""
            refreshStatus()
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
                health.state == CookieState.FILE_MISSING -> "missing"
                health.state == CookieState.EMPTY -> "empty"
                health.state == CookieState.BAD_FORMAT -> if (health.json) "JSON unsupported" else "invalid format"
                health.state == CookieState.NO_YOUTUBE_COOKIES -> "no YouTube cookies"
                health.expired -> "expired"
                !health.signedIn -> "not signed in"
                health.signInExpiry > 0L -> {
                    val until = SimpleDateFormat("dd MMM yyyy", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.format(Date(health.signInExpiry * 1000L))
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
                if (selectedSet == name) {
                    selectedSet = ""
                    verificationGeneration++
                    verifying = false
                    verificationMessage = ""
                }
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
