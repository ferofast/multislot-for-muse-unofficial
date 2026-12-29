package id.ferofast.musemulti.spike

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * MultiSlot for Muse — Unofficial (v1.7): unlimited isolated WebView profile slots, each
 * holding a manual muse.ai login.
 *
 * Hard limits (blueprint + pengguna's decisions, 22 Des 2026):
 * manual login only, no password storage, no script injection into
 * Muse, no automation. Per-slot proxy (user's own):
 * optional host:port per slot, applied on entering that slot and
 * cleared on the front page; proxy passwords are never stored.
 * Application id, profile names (slot-a/slot-b first) and the
 * slot_names preferences are unchanged from the spike so existing
 * sessions and slot names carry over on update.
 */
class MainActivity : Activity() {

    private data class Slot(
        var name: String,
        val profileName: String,
        var colorIndex: Int,
        var note: String = "",
        var proxy: String = "",
        var webView: WebView? = null
    )

    // Dynamic slots, no app-imposed cap (50+ supported; practical
    // limit is phone storage/RAM). First run / upgrade from v1.1
    // migrates the original 10 profiles slot-a .. slot-j so every
    // existing login carries over; added slots are slot-11, slot-12,
    // ... with numbers never reused.
    private val slots: MutableList<Slot> = mutableListOf()

    private var activeIndex = 0
    private var multiProfileSupported = false

    private lateinit var activeDot: View
    private lateinit var activeLabel: TextView
    private lateinit var slotRow: LinearLayout
    private lateinit var slotScroll: HorizontalScrollView
    private lateinit var container: FrameLayout
    private lateinit var lockOverlay: LinearLayout
    private lateinit var lockPinInput: EditText
    private lateinit var lockBiometricButton: Button
    private lateinit var homeOverlay: ScrollView
    private lateinit var homeGrid: LinearLayout
    private lateinit var homeCount: TextView
    private lateinit var homeSearch: EditText
    private lateinit var ipResult: TextView
    private var atHome = true
    // Host pengguna explicitly chose from the slot menu (shifter):
    // that one navigation skips the unknown-domain dialog.
    private var menuHostOnce: String? = null

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null

    // App lock state. Default OFF; only ever enabled by the user
    // creating a PIN in Settings.
    private var locked = false
    private var backgroundAtElapsed = 0L
    private var failedPinAttempts = 0
    private var pinCooldownUntilElapsed = 0L
    private var biometricSignal: CancellationSignal? = null

    companion object {
        private const val HOME_URL = "https://muse.ai"
        private const val REQ_FILE_CHOOSER = 1001
        private const val REQ_WEB_PERMISSIONS = 1002
        private const val LOCK_AFTER_BACKGROUND_MS = 60_000L

        // Preset slot colours: name to colour.
        private val PALETTE: List<Pair<String, Int>> = listOf(
            "Biru" to Color.rgb(33, 150, 243),
            "Hijau" to Color.rgb(67, 160, 71),
            "Oranye" to Color.rgb(251, 140, 0),
            "Ungu" to Color.rgb(142, 36, 170),
            "Merah" to Color.rgb(229, 57, 53),
            "Toska" to Color.rgb(0, 137, 123),
            "Pink" to Color.rgb(216, 27, 96),
            "Cokelat" to Color.rgb(109, 76, 65),
            "Indigo" to Color.rgb(57, 73, 171),
            "Abu" to Color.rgb(84, 110, 122)
        )

        // Hosts allowed to navigate inside the WebView without asking.
        // Muse login bounces through Meta auth (auth.meta.com OIDC
        // callback etc.), so the official Meta/Facebook/Instagram auth
        // domains load directly in-app — asking would break the login
        // flow and sending the callback to an external browser would
        // put the session in the wrong profile. Anything else HTTPS
        // asks first; HTTP is always blocked.
        private val ALLOWED_HOST_SUFFIXES = listOf(
            "muse.ai",
            "meta.com",
            "facebook.com",
            "instagram.com",
            "accounts.google.com",
            "recaptcha.net",
            "hcaptcha.com",
            "challenges.cloudflare.com",
            "appleid.apple.com",
            "login.microsoftonline.com"
        )
    }

    // ---------- preferences ----------

    private fun namePrefs() = getSharedPreferences("slot_names", MODE_PRIVATE)
    private fun metaPrefs() = getSharedPreferences("slot_meta", MODE_PRIVATE)
    private fun lockPrefs() = getSharedPreferences("app_lock", MODE_PRIVATE)
    private fun publicPrefs() = getSharedPreferences("public_release", MODE_PRIVATE)

    private fun loadSlotConfig() {
        val names = namePrefs()
        val meta = metaPrefs()
        // Persisted profile list is the source of truth from v1.2 on.
        var profiles = meta.getString("profiles", null)
            ?.split(",")?.map { it.trim() }
            ?.filter { it.matches(Regex("slot-[a-z0-9-]+")) }
            ?.distinct()
            .orEmpty()
        if (profiles.isEmpty()) {
            // Fresh install or upgrade from <=v1.1: original 10 slots,
            // honouring any saved order from the old version.
            val legacy = (0 until 10).map { "slot-${'a' + it}" }
            val savedOrder = meta.getString("order", null)
                ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            profiles = if (savedOrder != null &&
                savedOrder.toSet() == legacy.toSet() &&
                savedOrder.size == legacy.size
            ) savedOrder else legacy
            meta.edit().putString("profiles", profiles.joinToString(","))
                .putInt("next_slot_number", 11).apply()
        }
        slots.clear()
        profiles.forEachIndexed { i, profile ->
            val defaultName = when {
                profile.length == 6 && profile[5] in 'a'..'j' ->
                    "Slot ${profile[5].uppercaseChar()}"
                else -> "Slot ${profile.removePrefix("slot-")}"
            }
            slots.add(
                Slot(
                    name = names.getString(profile, null) ?: defaultName,
                    profileName = profile,
                    colorIndex = meta.getInt("color_$profile", i % PALETTE.size)
                        .coerceIn(0, PALETTE.lastIndex),
                    note = meta.getString("note_$profile", "") ?: "",
                    proxy = meta.getString("proxy_$profile", "") ?: ""
                )
            )
        }
        if (slots.isEmpty()) {
            slots.add(Slot("Slot A", "slot-a", 0))
            saveProfiles()
        }
        activeIndex = activeIndex.coerceIn(0, slots.lastIndex)
    }

    private fun saveProfiles() {
        metaPrefs().edit()
            .putString("profiles", slots.joinToString(",") { it.profileName })
            .putString("order", slots.joinToString(",") { it.profileName })
            .apply()
    }

    /** Add a brand-new isolated slot and switch to it. No cap. */
    private fun addSlot() {
        if (!multiProfileSupported) {
            toast("Multi-profile tidak didukung di HP ini")
            return
        }
        val meta = metaPrefs()
        var n = meta.getInt("next_slot_number", 11).coerceAtLeast(11)
        while (slots.any { it.profileName == "slot-$n" }) n++
        val slot = Slot("Slot $n", "slot-$n", slots.size % PALETTE.size)
        slots.add(slot)
        meta.edit().putInt("next_slot_number", n + 1).apply()
        namePrefs().edit().putString(slot.profileName, slot.name).apply()
        saveProfiles()
        switchSlot(slots.lastIndex, force = true)
        toast("${slot.name} ditambah — total ${slots.size} slot. Silakan login.")
    }

    private fun saveOrder() = saveProfiles()

    // ---------- lifecycle / UI ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSlotConfig()
        multiProfileSupported =
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        val root = FrameLayout(this)

        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Top bar: active slot colour dot + name, settings button.
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 16, 8)
        }
        activeDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(36, 36).apply {
                marginEnd = 16
            }
        }
        topBar.addView(Button(this).apply {
            text = "⌂ Depan"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = roundedBackground(Color.rgb(22, 163, 74), 36f)
            setOnClickListener { showHome() }
        })
        topBar.addView(activeDot)
        activeLabel = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(activeLabel)
        topBar.addView(Button(this).apply {
            text = "+"
            textSize = 20f
            isAllCaps = false
            contentDescription = "Tambah akun / slot"
            setOnClickListener { addSlot() }
        })
        topBar.addView(Button(this).apply {
            text = "Pengaturan"
            isAllCaps = false
            setOnClickListener { showSettings() }
        })
        main.addView(topBar)

        // Horizontally scrolling slot bar.
        slotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12, 4, 12, 8)
        }
        slotScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(slotRow)
        }
        main.addView(slotScroll)

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(actionButton("Muat Ulang") { activeWebView()?.reload() })
        actionRow.addView(actionButton("Beranda Muse") { activeWebView()?.loadUrl(HOME_URL) })
        main.addView(actionRow)


        container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        main.addView(container)
        root.addView(main)

        homeOverlay = buildHomeOverlay()
        root.addView(homeOverlay)
        lockOverlay = buildLockOverlay()
        root.addView(lockOverlay)

        setContentView(root)
        refreshSlotBar()
        updateActiveUi()

        if (!multiProfileSupported) {
            // Blueprint rule: never silently mix sessions in one profile.
            AlertDialog.Builder(this)
                .setTitle("Multi-profile tidak didukung")
                .setMessage(
                    "WebView di HP ini tidak mendukung MULTI_PROFILE, jadi sesi " +
                        "login terpisah per slot tidak bisa dibuat dengan cara ini. " +
                        "Screenshot layar ini dan laporkan hasilnya."
                )
                .setPositiveButton("OK", null)
                .show()
        }
        // v1.3: front page first. No account WebView loads until the
        // user taps a slot on the home grid.
        showHome()

        if (isLockEnabled()) {
            showLock()
        }
        maybeShowPublicDisclaimer()
    }

    private fun disclaimerText(): String =
        "Aplikasi ini TIDAK RESMI dan tidak berafiliasi dengan Meta. " +
            "Muse adalah merek milik Meta.\n\n" +
            "Aplikasi ini hanya membuka muse.ai di profil WebView " +
            "terpisah. Login dilakukan manual oleh Anda langsung di " +
            "halaman resmi Muse/Meta. Aplikasi tidak mengumpulkan, " +
            "menyimpan, atau mengirim password Anda ke pembuat aplikasi, " +
            "tidak punya server sendiri dan tidak menyuntikkan script. " +
            "Proxy per slot bersifat opsional dan hanya memakai proxy " +
            "yang Anda isi sendiri — gunakan proxy milik Anda, jangan " +
            "proxy publik gratisan. Tombol Cek IP menghubungi layanan " +
            "ipapi.co/ipify.org untuk menampilkan IP publik Anda. " +
            "Shortcut shifter.io adalah proxy web pihak ketiga: jangan " +
            "pernah login akun apa pun lewat sana.\n\n" +
            "Risiko yang tetap ada: Meta dapat meminta verifikasi " +
            "tambahan, membatasi, atau menutup akun sesuai ketentuan " +
            "mereka. Gunakan hanya akun milik Anda sendiri dan patuhi " +
            "Ketentuan Layanan Meta/Muse. Pembuat aplikasi tidak " +
            "bertanggung jawab atas pembatasan akun atau kehilangan " +
            "akses.\n\n" +
            "Izin kamera/mikrofon hanya diminta saat halaman Muse " +
            "memintanya untuk fitur foto/suara.\n\n" +
            "Hanya pasang APK dari sumber resmi pembuat dan cocokkan " +
            "SHA-256-nya. APK modifikasi dari pihak lain bukan " +
            "tanggung jawab pembuat."

    private fun maybeShowPublicDisclaimer() {
        if (publicPrefs().getBoolean("disclaimer_v2_accepted", false)) return
        AlertDialog.Builder(this)
            .setTitle("MultiSlot for Muse — Unofficial")
            .setMessage(disclaimerText())
            .setCancelable(false)
            .setNegativeButton("Keluar") { _, _ -> finish() }
            .setPositiveButton("Saya mengerti") { _, _ ->
                publicPrefs().edit()
                    .putBoolean("disclaimer_v2_accepted", true).apply()
            }
            .show()
    }

    private fun showPrivacyDisclaimer() {
        AlertDialog.Builder(this)
            .setTitle("Privasi & disclaimer")
            .setMessage(disclaimerText())
            .setPositiveButton("OK", null)
            .show()
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }

    private fun activeSlot(): Slot = slots[activeIndex]
    private fun activeWebView(): WebView? = activeSlot().webView

    private fun roundedBackground(color: Int, radiusPx: Float = 28f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(color)
        }

    private fun lightTint(color: Int): Int = Color.rgb(
        Color.red(color) + (255 - Color.red(color)) * 3 / 4,
        Color.green(color) + (255 - Color.green(color)) * 3 / 4,
        Color.blue(color) + (255 - Color.blue(color)) * 3 / 4
    )

    private fun refreshSlotBar() {
        slotRow.removeAllViews()
        slots.forEachIndexed { index, slot ->
            val color = PALETTE[slot.colorIndex].second
            val isActive = index == activeIndex
            val btn = Button(this).apply {
                text = if (slot.note.isNotBlank()) "${slot.name} ✎" else slot.name
                isAllCaps = false
                minWidth = 240
                setTextColor(if (isActive) Color.WHITE else Color.rgb(33, 33, 33))
                if (isActive) setTypeface(typeface, Typeface.BOLD)
                background = roundedBackground(if (isActive) color else lightTint(color))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 12 }
                setOnClickListener { switchSlot(index) }
                setOnLongClickListener { showSlotMenu(index); true }
            }
            slotRow.addView(btn)
        }
        slotRow.addView(Button(this).apply {
            text = "+ Tambah"
            isAllCaps = false
            minWidth = 240
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = roundedBackground(Color.rgb(46, 125, 50))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 12 }
            setOnClickListener { addSlot() }
        })
        // Keep the active slot visible in the scrolling bar.
        slotScroll.post {
            val child = slotRow.getChildAt(activeIndex)
            if (child != null) slotScroll.smoothScrollTo(child.left - 24, 0)
        }
    }

    private fun updateActiveUi() {
        val slot = activeSlot()
        val color = PALETTE[slot.colorIndex].second
        activeLabel.text = "${slot.name}  (${activeIndex + 1}/${slots.size})"
        activeDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        refreshSlotBar()
        if (::homeGrid.isInitialized) refreshHomeGrid()
    }

    // ---------- front page (v1.3) ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun avatarEmoji(slot: Slot): String {
        val emojis = listOf(
            "🤖", "🦊", "🐼", "🚀", "🌙", "🔥", "⭐", "🍀",
            "💎", "🎧", "🦉", "🐯", "🦁", "🐸", "🦄", "🐙",
            "🌈", "⚡", "🎮", "🏆", "🌸", "🍩", "🎸", "🛸"
        )
        // Deterministic per profile: same icon every launch.
        val h = slot.profileName.fold(0) { acc, c -> acc * 31 + c.code }
        return emojis[((h % emojis.size) + emojis.size) % emojis.size]
    }

    private fun showHome() {
        atHome = true
        if (::homeOverlay.isInitialized) {
            refreshHomeGrid()
            homeOverlay.visibility = View.VISIBLE
            homeOverlay.bringToFront()
            if (::lockOverlay.isInitialized && locked) lockOverlay.bringToFront()
        }
        // Free the account WebView; session stays in its profile.
        if (slots.isNotEmpty()) releaseWebView(activeSlot())
        clearProxy()
    }

    private fun buildHomeOverlay(): ScrollView {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(26), dp(20), dp(24))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(TextView(this).apply {
            text = "MULTISLOT MUSE"
            textSize = 12f
            letterSpacing = 0.18f
            setTextColor(Color.argb(200, 255, 255, 255))
            setTypeface(typeface, Typeface.BOLD)
        })
        titles.addView(TextView(this).apply {
            text = "Pilih Akun"
            textSize = 30f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        homeCount = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.argb(210, 255, 255, 255))
        }
        titles.addView(homeCount)
        header.addView(titles)
        header.addView(Button(this).apply {
            text = "⚙"
            textSize = 20f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(40, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { showSettings() }
        })
        content.addView(header)

        homeSearch = EditText(this).apply {
            hint = "🔍  Cari akun…"
            setHintTextColor(Color.argb(180, 255, 255, 255))
            setTextColor(Color.WHITE)
            setSingleLine(true)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = roundedBackground(Color.argb(32, 255, 255, 255), dp(18).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18); bottomMargin = dp(6) }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) = refreshHomeGrid()
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }
        content.addView(homeSearch)

        // IP check (v1.7): front page = direct connection (proxy
        // cleared), so this shows the phone's own public IP.
        val ipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        ipResult = TextView(this).apply {
            text = "IP publik: belum dicek"
            textSize = 13f
            setTextColor(Color.argb(220, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        ipRow.addView(ipResult)
        ipRow.addView(Button(this).apply {
            text = "🌐 Cek IP"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = roundedBackground(Color.rgb(22, 163, 74), dp(18).toFloat())
            setOnClickListener { checkPublicIp() }
        })
        content.addView(ipRow)

        homeGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(homeGrid)
        content.addView(TextView(this).apply {
            text = "Tekan lama akun buat ganti nama, warna, atau hapus"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(180, 255, 255, 255))
            setPadding(0, dp(14), 0, 0)
        })

        return ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.rgb(23, 18, 51),
                    Color.rgb(43, 22, 96),
                    Color.rgb(13, 43, 82)
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            addView(content)
        }
    }

    private fun homeCard(slot: Slot?, index: Int): View {
        val isAdd = slot == null
        val color = if (slot != null) PALETTE[slot.colorIndex].second
            else Color.rgb(22, 163, 74)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(16), dp(6), dp(13))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                if (isAdd) {
                    setColor(Color.argb(28, 74, 222, 128))
                    setStroke(dp(2), Color.argb(220, 74, 222, 128))
                } else {
                    setColor(Color.argb(28, 255, 255, 255))
                    setStroke(dp(1), Color.argb(45, 255, 255, 255))
                }
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(6); marginStart = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (isAdd) addSlot() else switchSlot(index, force = true)
            }
            if (!isAdd) setOnLongClickListener { showSlotMenu(index); true }
        }
        val darker = Color.rgb(
            (Color.red(color) * 0.62).toInt(),
            (Color.green(color) * 0.62).toInt(),
            (Color.blue(color) * 0.62).toInt()
        )
        card.addView(TextView(this).apply {
            text = if (isAdd) "+" else avatarEmoji(slot!!)
            textSize = if (isAdd) 30f else 27f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            if (isAdd) setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(color, darker)
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), Color.argb(160, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58))
        })
        card.addView(TextView(this).apply {
            text = if (isAdd) "Tambah" else slot!!.name
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(9), 0, 0)
        })
        if (!isAdd) {
            card.addView(TextView(this).apply {
                text = "⋮"
                textSize = 20f
                gravity = Gravity.END
                setTextColor(Color.argb(220, 255, 255, 255))
                setPadding(dp(10), 0, dp(10), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                isClickable = true
                setOnClickListener { showSlotMenu(index) }
            })
        }
        card.addView(TextView(this).apply {
            text = when {
                isAdd -> "akun baru"
                slot!!.proxy.isNotBlank() && slot.note.isNotBlank() -> "🌐 ${slot.note}"
                slot.proxy.isNotBlank() -> "🌐 proxy"
                else -> slot.note
            }
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(Color.argb(200, 255, 255, 255))
        })
        return card
    }

    private fun checkPublicIp() {
        ipResult.text = "IP publik: mengecek…"
        Thread {
            val result = try {
                val conn = java.net.URL("https://ipapi.co/json/")
                    .openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "MultiSlotMuse/1.7")
                val body = conn.inputStream.bufferedReader().readText()
                val json = org.json.JSONObject(body)
                val ip = json.optString("ip", "?")
                val city = json.optString("city", "")
                val country = json.optString("country_name", "")
                "IP publik: $ip" +
                    if (country.isNotBlank()) "\n$city, $country" else ""
            } catch (e: Exception) {
                try {
                    val conn = java.net.URL("https://api.ipify.org")
                        .openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    "IP publik: " + conn.inputStream.bufferedReader().readText().trim()
                } catch (e2: Exception) {
                    "IP publik: gagal cek (koneksi?)"
                }
            }
            runOnUiThread { ipResult.text = result }
        }.start()
    }

    private fun refreshHomeGrid() {
        if (!::homeGrid.isInitialized) return
        homeCount.text = "${slots.size} akun tersimpan · ketuk buat masuk"
        val query = if (::homeSearch.isInitialized)
            homeSearch.text.toString().trim().lowercase() else ""
        val visible = slots.withIndex().filter { (_, slot) ->
            query.isEmpty() || slot.name.lowercase().contains(query) ||
                slot.note.lowercase().contains(query)
        }
        homeGrid.removeAllViews()
        val cells: List<Pair<Slot?, Int>> =
            visible.map { it.value to it.index } + (null to -1)
        cells.chunked(3).forEach { rowCells ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            }
            rowCells.forEach { (slot, index) -> row.addView(homeCard(slot, index)) }
            repeat(3 - rowCells.size) {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    ).apply { marginEnd = dp(6); marginStart = dp(6) }
                })
            }
            homeGrid.addView(row)
        }
    }

    // ---------- slots / WebViews ----------

    private fun createSlotWebView(slot: Slot): WebView {
        // Create the isolated profile first, then bind it to the WebView
        // BEFORE any URL is loaded.
        ProfileStore.getInstance().getOrCreateProfile(slot.profileName)
        val wv = WebView(this)
        WebViewCompat.setProfile(wv, slot.profileName)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            // Default user agent on purpose: no spoofing.
        }
        // No JavaScript interface is registered anywhere in this app.
        wv.webViewClient = SlotWebViewClient(slot)
        wv.webChromeClient = SlotChromeClient()
        wv.setDownloadListener { url, _, _, _, _ ->
            toast("Unduhan dibuka di browser luar: ${Uri.parse(url).host}")
            openExternal(url)
        }
        return wv
    }

    /** Create a slot's WebView on first open; later opens reuse it. */
    private fun ensureSlotWebView(index: Int): WebView {
        val slot = slots[index]
        slot.webView?.let { return it }
        val wv = createSlotWebView(slot)
        slot.webView = wv
        wv.visibility = View.GONE
        container.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        wv.loadUrl(HOME_URL)
        return wv
    }

    private fun releaseWebView(slot: Slot) {
        // Session lives in the isolated profile, not the WebView, so
        // destroying inactive WebViews keeps RAM flat with 50+ slots;
        // the slot reloads (still logged in) when reopened.
        slot.webView?.let { wv ->
            container.removeView(wv)
            wv.stopLoading()
            wv.onPause()
            wv.destroy()
        }
        slot.webView = null
    }

    private fun switchSlot(
        index: Int,
        force: Boolean = false,
        initialUrl: String? = null
    ) {
        if (!multiProfileSupported) return
        atHome = false
        if (::homeOverlay.isInitialized) homeOverlay.visibility = View.GONE
        if (index == activeIndex && !force && activeWebView() != null) {
            activeWebView()?.visibility = View.VISIBLE
            return
        }
        if (index != activeIndex) releaseWebView(activeSlot())
        activeIndex = index
        updateActiveUi()
        // Proxy first, page load second, so the slot never loads on
        // the wrong connection.
        applyProxy(slots[index]) {
            if (atHome || activeIndex != index) return@applyProxy
            ensureSlotWebView(index).apply {
                visibility = View.VISIBLE
                onResume()
                if (initialUrl != null) loadUrl(initialUrl)
            }
        }
    }

    private fun showSlotMenu(index: Int) {
        val slot = slots[index]
        val items = arrayOf(
            "Ganti nama",
            "Ganti warna",
            "Catatan",
            if (slot.proxy.isBlank()) "Proxy slot ini: normal"
            else "Proxy slot ini: ${slot.proxy}",
            "Buka shifter.io/web-proxy",
            "Geser ke kiri",
            "Geser ke kanan",
            "Hapus data slot ini",
            "Hapus slot ini (permanen)"
        )
        val builder = AlertDialog.Builder(this)
            .setTitle(slot.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> renameSlot(index)
                    1 -> pickSlotColor(index)
                    2 -> editSlotNote(index)
                    3 -> editSlotProxy(index)
                    4 -> confirmOpenShifter(index)
                    5 -> moveSlot(index, -1)
                    6 -> moveSlot(index, +1)
                    7 -> confirmDeleteSlot(index)
                    8 -> confirmRemoveSlot(index)
                }
            }
            .setNegativeButton("Batal", null)
        if (slot.note.isNotBlank()) builder.setMessage(slot.note)
        builder.show()
    }

    private fun renameSlot(index: Int) {
        val slot = slots[index]
        val input = EditText(this).apply {
            setText(slot.name)
            setSelection(text.length)
            setSingleLine(true)
            hint = "Nama slot"
        }
        AlertDialog.Builder(this)
            .setTitle("Ganti nama slot")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = input.text.toString().trim().take(24)
                if (newName.isNotEmpty()) {
                    slot.name = newName
                    namePrefs().edit().putString(slot.profileName, newName).apply()
                    updateActiveUi()
                    toast("Nama slot diganti: $newName")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun pickSlotColor(index: Int) {
        val slot = slots[index]
        val names = PALETTE.mapIndexed { i, (name, _) ->
            if (i == slot.colorIndex) "$name ✓" else name
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Warna ${slot.name}")
            .setItems(names) { _, which ->
                slot.colorIndex = which
                metaPrefs().edit()
                    .putInt("color_${slot.profileName}", which).apply()
                updateActiveUi()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun editSlotNote(index: Int) {
        val slot = slots[index]
        val input = EditText(this).apply {
            setText(slot.note)
            setSelection(text.length)
            hint = "Catatan kecil untuk slot ini"
            minLines = 3
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this)
            .setTitle("Catatan ${slot.name}")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                slot.note = input.text.toString().trim().take(500)
                metaPrefs().edit()
                    .putString("note_${slot.profileName}", slot.note).apply()
                updateActiveUi()
                toast("Catatan disimpan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun moveSlot(index: Int, delta: Int) {
        val target = index + delta
        if (target !in slots.indices) {
            toast("Sudah di ujung")
            return
        }
        val moved = slots.removeAt(index)
        slots.add(target, moved)
        if (activeIndex == index) {
            activeIndex = target
        } else if (activeIndex == target) {
            activeIndex = index
        }
        saveOrder()
        updateActiveUi()
    }

    private fun confirmDeleteSlot(index: Int) {
        if (!multiProfileSupported) return
        val slot = slots[index]
        AlertDialog.Builder(this)
            .setTitle("Hapus data ${slot.name}?")
            .setMessage(
                "Sesi login dan semua data WebView ${slot.name} akan dihapus " +
                    "permanen. Slot lain tidak terpengaruh. Nama, warna, dan " +
                    "catatan slot tetap tersimpan."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> deleteSlotData(index) }
            .show()
    }

    private fun deleteSlotData(index: Int) {
        val slot = slots[index]
        releaseWebView(slot)
        val deleted = ProfileStore.getInstance().deleteProfile(slot.profileName)
        if (index == activeIndex) {
            ensureSlotWebView(index).visibility = View.VISIBLE
        }
        // Inactive slots stay unloaded until next opened.
        toast("Data ${slot.name} dihapus (profil terhapus: $deleted). Silakan login ulang.")
    }

    private fun confirmRemoveSlot(index: Int) {
        if (slots.size <= 1) {
            toast("Minimal harus ada 1 slot")
            return
        }
        val slot = slots[index]
        AlertDialog.Builder(this)
            .setTitle("Hapus ${slot.name} permanen?")
            .setMessage(
                "Slot ${slot.name} beserta sesi login dan semua datanya " +
                    "akan dihapus permanen. Slot lain tidak terpengaruh. " +
                    "Ini tidak bisa dibatalkan."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus slot") { _, _ -> removeSlot(index) }
            .show()
    }

    private fun removeSlot(index: Int) {
        val slot = slots[index]
        releaseWebView(slot)
        if (multiProfileSupported) {
            ProfileStore.getInstance().deleteProfile(slot.profileName)
        }
        namePrefs().edit().remove(slot.profileName).apply()
        metaPrefs().edit()
            .remove("color_${slot.profileName}")
            .remove("note_${slot.profileName}")
            .remove("proxy_${slot.profileName}")
            .apply()
        slots.removeAt(index)
        if (activeIndex > index) activeIndex--
        activeIndex = activeIndex.coerceIn(0, slots.lastIndex)
        saveProfiles()
        if (!atHome) ensureSlotWebView(activeIndex).visibility = View.VISIBLE
        updateActiveUi()
        toast("${slot.name} dihapus — sisa ${slots.size} slot")
    }

    // ---------- shifter shortcut (v1.6) ----------

    private fun confirmOpenShifter(index: Int) {
        val slot = slots[index]
        AlertDialog.Builder(this)
            .setTitle("Buka shifter.io di ${slot.name}?")
            .setMessage(
                "Situsnya dibuka di dalam slot ini, cuma buat membuka " +
                    "situs.\n\nJANGAN login Muse atau akun apa pun lewat " +
                    "halaman proxy pihak ketiga itu — password dan sesi " +
                    "login bisa lewat server mereka."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Buka situs") { _, _ ->
                menuHostOnce = "shifter.io"
                switchSlot(
                    index,
                    force = true,
                    initialUrl = "https://shifter.io/web-proxy"
                )
            }
            .show()
    }

    // ---------- per-slot proxy (v1.4) ----------

    private fun proxySupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    /** Normalise "host:port" / "scheme://host:port"; null if invalid. */
    private fun normaliseProxy(raw: String): String? {
        var v = raw.trim()
        if (v.isEmpty()) return ""
        if (!v.contains("://")) v = "http://$v"
        val uri = try { Uri.parse(v) } catch (e: Exception) { return null }
        val scheme = uri.scheme?.lowercase()
        if (scheme !in listOf("http", "https", "socks5")) return null
        val host = uri.host ?: return null
        val port = uri.port
        if (port !in 1..65535) return null
        // Credentials in the URL are refused: passwords are never stored.
        if (uri.userInfo != null) return null
        return "$scheme://$host:$port"
    }

    private fun applyProxy(slot: Slot, then: () -> Unit) {
        if (!proxySupported()) {
            if (slot.proxy.isNotBlank()) {
                toast("WebView HP ini tidak mendukung proxy — ${slot.name} jalan normal")
            }
            then()
            return
        }
        val controller = ProxyController.getInstance()
        if (slot.proxy.isBlank()) {
            controller.clearProxyOverride({ it.run() }) { then() }
        } else {
            val config = ProxyConfig.Builder()
                .addProxyRule(slot.proxy)
                .build()
            controller.setProxyOverride(config, { it.run() }) {
                toast("${slot.name} lewat proxy ${slot.proxy}")
                then()
            }
        }
    }

    private fun clearProxy() {
        if (proxySupported()) {
            ProxyController.getInstance().clearProxyOverride({ it.run() }) {}
        }
    }

    private fun editSlotProxy(index: Int) {
        val slot = slots[index]
        val input = EditText(this).apply {
            setText(slot.proxy)
            setSelection(text.length)
            setSingleLine(true)
            hint = "host:port atau socks5://host:port"
        }
        AlertDialog.Builder(this)
            .setTitle("Proxy ${slot.name}")
            .setMessage(
                "Kosongkan buat koneksi normal. Contoh: 1.2.3.4:8080 " +
                    "atau socks5://1.2.3.4:1080.\n\n" +
                    "Pakai proxy milik pengguna sendiri, jangan proxy publik " +
                    "gratisan (bisa menyadap login). Password proxy tidak " +
                    "disimpan; kalau proxy minta login, aplikasi akan " +
                    "menanyakannya saat itu juga."
            )
            .setView(input)
            .setNegativeButton("Batal", null)
            .setNeutralButton("Hapus proxy") { _, _ ->
                slot.proxy = ""
                metaPrefs().edit().remove("proxy_${slot.profileName}").apply()
                updateActiveUi()
                toast("${slot.name}: koneksi normal")
            }
            .setPositiveButton("Simpan") { _, _ ->
                val normalised = normaliseProxy(input.text.toString())
                if (normalised == null) {
                    toast("Format proxy tidak valid — tidak disimpan")
                } else {
                    slot.proxy = normalised
                    metaPrefs().edit()
                        .putString("proxy_${slot.profileName}", normalised)
                        .apply()
                    updateActiveUi()
                    toast(
                        if (normalised.isBlank()) "${slot.name}: koneksi normal"
                        else "${slot.name}: proxy $normalised"
                    )
                }
            }
            .show()
    }

    // ---------- settings ----------

    private fun appVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun showSettings() {
        val lockOn = isLockEnabled()
        val items = if (lockOn) {
            arrayOf("Kunci aplikasi: NYALA — matikan", "Ganti PIN", "Privasi & disclaimer", "Tentang", "Status teknis")
        } else {
            arrayOf("Kunci aplikasi: MATI — nyalakan", "Privasi & disclaimer", "Tentang", "Status teknis")
        }
        AlertDialog.Builder(this)
            .setTitle("Pengaturan")
            .setItems(items) { _, which ->
                when {
                    !lockOn && which == 0 -> startEnableLock()
                    lockOn && which == 0 -> startDisableLock()
                    lockOn && which == 1 -> startChangePin()
                    which == items.lastIndex - 2 -> showPrivacyDisclaimer()
                    which == items.lastIndex - 1 -> showAbout()
                    which == items.lastIndex -> showTechStatus()
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("MultiSlot for Muse — Unofficial")
            .setMessage(
                "Versi ${appVersionName()}\n\n" +
                    "Slot akun Muse tanpa batas jumlah (tombol + untuk " +
                    "menambah, 50+ bisa), sesi login terpisah per slot. " +
                    "Login manual di muse.ai, koneksi normal HP. " +
                    "Aplikasi tidak resmi, tidak berafiliasi dengan Meta. " +
                    "Lihat Pengaturan > Privasi & disclaimer.\n\n" +
                    "Tekan tombol + untuk tambah akun. Tekan lama tombol " +
                    "slot untuk ganti nama, warna, " +
                    "catatan, urutan, hapus data, atau hapus slot."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showTechStatus() {
        val webViewPkg = WebViewCompat.getCurrentWebViewPackage(this)
        val webViewVersion = webViewPkg?.let { "${it.packageName} ${it.versionName}" }
            ?: "tidak diketahui"
        AlertDialog.Builder(this)
            .setTitle("Status teknis")
            .setMessage(
                "Versi aplikasi: ${appVersionName()}\n" +
                    "MULTI_PROFILE: ${if (multiProfileSupported) "YA" else "TIDAK"}\n" +
                    "WebView: $webViewVersion\n" +
                    "Slot aktif: ${activeSlot().name} (${activeSlot().profileName})\n" +
                    "Total slot: ${slots.size}\n" +
                    "Kunci aplikasi: ${if (isLockEnabled()) "NYALA" else "MATI"}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- app lock (optional, default off) ----------

    private fun isLockEnabled(): Boolean = lockPrefs().getBoolean("enabled", false)

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    private fun storePin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        lockPrefs().edit()
            .putBoolean("enabled", true)
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(hashPin(pin, salt), Base64.NO_WRAP))
            .apply()
    }

    private fun verifyPin(pin: String): Boolean {
        val prefs = lockPrefs()
        val saltB64 = prefs.getString("salt", null) ?: return false
        val hashB64 = prefs.getString("hash", null) ?: return false
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        val expected = Base64.decode(hashB64, Base64.NO_WRAP)
        return MessageDigest.isEqual(hashPin(pin, salt), expected)
    }

    private fun clearPin() {
        lockPrefs().edit().clear().apply()
    }

    private fun pinInput(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        gravity = Gravity.CENTER
        textSize = 20f
    }

    private fun isValidPinFormat(pin: String): Boolean =
        pin.length in 4..6 && pin.all { it.isDigit() }

    private fun startEnableLock() {
        AlertDialog.Builder(this)
            .setTitle("Nyalakan kunci aplikasi?")
            .setMessage(
                "Aplikasi akan terkunci saat dibuka dan setelah lebih dari " +
                    "1 menit di background. Buka kunci pakai PIN yang pengguna " +
                    "buat, atau biometrik perangkat bila tersedia.\n\n" +
                    "PERINGATAN: kalau PIN lupa, satu-satunya jalan adalah " +
                    "hapus data aplikasi — semua sesi login slot akan hilang."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Buat PIN") { _, _ -> promptNewPin { pin ->
                storePin(pin)
                toast("Kunci aplikasi NYALA")
            } }
            .show()
    }

    private fun promptNewPin(onDone: (String) -> Unit) {
        val first = pinInput("PIN baru (4-6 digit)")
        AlertDialog.Builder(this)
            .setTitle("Buat PIN")
            .setView(first)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Lanjut") { _, _ ->
                val pin = first.text.toString()
                if (!isValidPinFormat(pin)) {
                    toast("PIN harus 4-6 digit angka")
                    return@setPositiveButton
                }
                val second = pinInput("Ulangi PIN")
                AlertDialog.Builder(this)
                    .setTitle("Konfirmasi PIN")
                    .setView(second)
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Simpan") { _, _ ->
                        if (second.text.toString() == pin) {
                            onDone(pin)
                        } else {
                            toast("PIN tidak sama, ulangi dari pengaturan")
                        }
                    }
                    .show()
            }
            .show()
    }

    private fun promptCurrentPin(title: String, onVerified: () -> Unit) {
        val input = pinInput("PIN saat ini")
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setNegativeButton("Batal", null)
            .setPositiveButton("OK") { _, _ ->
                if (verifyPin(input.text.toString())) {
                    onVerified()
                } else {
                    toast("PIN salah")
                }
            }
            .show()
    }

    private fun startDisableLock() {
        promptCurrentPin("Matikan kunci — masukkan PIN") {
            clearPin()
            toast("Kunci aplikasi MATI")
        }
    }

    private fun startChangePin() {
        promptCurrentPin("Ganti PIN — masukkan PIN saat ini") {
            promptNewPin { pin ->
                storePin(pin)
                toast("PIN diganti")
            }
        }
    }

    private fun buildLockOverlay(): LinearLayout {
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            setBackgroundColor(Color.rgb(250, 250, 250))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        overlay.addView(TextView(this).apply {
            text = "MultiSlot terkunci"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        overlay.addView(TextView(this).apply {
            text = "Masukkan PIN untuk membuka"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 32)
        })
        lockPinInput = pinInput("PIN")
        overlay.addView(lockPinInput)
        overlay.addView(Button(this).apply {
            text = "Buka kunci"
            isAllCaps = false
            setOnClickListener { tryUnlockWithPin() }
        })
        lockBiometricButton = Button(this).apply {
            text = "Pakai biometrik"
            isAllCaps = false
            setOnClickListener { promptBiometric() }
        }
        overlay.addView(lockBiometricButton)
        return overlay
    }

    private fun biometricAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            getSystemService(BiometricManager::class.java)
                ?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Exception) {
            false
        }
    }

    private fun showLock() {
        locked = true
        lockPinInput.setText("")
        lockBiometricButton.visibility =
            if (biometricAvailable()) View.VISIBLE else View.GONE
        lockOverlay.visibility = View.VISIBLE
        // Hide content from recents/screenshots while locked.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun hideLock() {
        locked = false
        failedPinAttempts = 0
        biometricSignal?.cancel()
        biometricSignal = null
        lockPinInput.setText("")
        lockOverlay.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun tryUnlockWithPin() {
        val now = SystemClock.elapsedRealtime()
        if (now < pinCooldownUntilElapsed) {
            val waitSec = (pinCooldownUntilElapsed - now + 999) / 1000
            toast("Terlalu banyak PIN salah, tunggu $waitSec detik")
            return
        }
        if (verifyPin(lockPinInput.text.toString())) {
            hideLock()
            activeWebView()?.onResume()
        } else {
            failedPinAttempts++
            lockPinInput.setText("")
            if (failedPinAttempts >= 5) {
                failedPinAttempts = 0
                pinCooldownUntilElapsed = now + 30_000L
                toast("PIN salah 5 kali, tunggu 30 detik")
            } else {
                toast("PIN salah")
            }
        }
    }

    private fun promptBiometric() {
        if (Build.VERSION.SDK_INT < 28 || !biometricAvailable()) {
            toast("Biometrik tidak tersedia, pakai PIN")
            return
        }
        biometricSignal?.cancel()
        val signal = CancellationSignal()
        biometricSignal = signal
        val prompt = BiometricPrompt.Builder(this)
            .setTitle("Buka MultiSlot")
            .setNegativeButton("Pakai PIN", mainExecutor) { _, _ -> }
            .build()
        prompt.authenticate(
            signal,
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult?
                ) {
                    hideLock()
                    activeWebView()?.onResume()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    // Fall back to PIN entry; do not lock the user out.
                    // 13 = negative button, 10 = user canceled, 5 = canceled
                    // (framework error-code constants are not public on API 28).
                    if (errorCode != 13 && errorCode != 10 && errorCode != 5) {
                        toast("Biometrik gagal, pakai PIN")
                    }
                }
            }
        )
    }

    // ---------- WebView clients ----------

    private inner class SlotWebViewClient(private val slot: Slot) : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val uri = request.url
            val scheme = uri.scheme?.lowercase()
            // Sub-frames (captcha widgets, embeds) never prompt; only
            // main-frame navigation is a user-visible choice.
            if (!request.isForMainFrame) return false
            if (scheme == "https") {
                val host = uri.host?.lowercase() ?: ""
                val allowed = ALLOWED_HOST_SUFFIXES.any {
                    host == it || host.endsWith(".$it")
                }
                if (allowed) return false
                if (host == menuHostOnce) {
                    menuHostOnce = null
                    return false
                }
                // Unknown HTTPS host: ask, so an unknown domain is a
                // visible choice, never silently trusted. Show only
                // scheme/host/path — never the query, which can carry
                // auth codes or tokens.
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Buka domain lain?")
                    .setMessage("${slot.name} mau membuka:\n${uri.scheme}://${uri.host}${uri.path ?: ""}")
                    .setPositiveButton("Di dalam aplikasi") { _, _ -> view.loadUrl(uri.toString()) }
                    .setNeutralButton("Browser luar") { _, _ -> openExternal(uri.toString()) }
                    .setNegativeButton("Batal", null)
                    .show()
                return true
            }
            if (scheme == "http") {
                toast("HTTP diblokir (hanya HTTPS): ${uri.host}")
                return true
            }
            // intent:, mailto:, tel:, etc. go to the system.
            openExternal(uri.toString())
            return true
        }

        override fun onReceivedHttpAuthRequest(
            view: WebView,
            handler: android.webkit.HttpAuthHandler,
            host: String,
            realm: String
        ) {
            // Proxy (or site) asks for login: ask pengguna now, store nothing.
            val userInput = EditText(this@MainActivity).apply {
                hint = "Username"
                setSingleLine(true)
            }
            val passInput = EditText(this@MainActivity).apply {
                hint = "Password (tidak disimpan)"
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(userInput)
                addView(passInput)
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Login diminta: $host")
                .setView(box)
                .setNegativeButton("Batal") { _, _ -> handler.cancel() }
                .setPositiveButton("Masuk") { _, _ ->
                    handler.proceed(
                        userInput.text.toString(),
                        passInput.text.toString()
                    )
                }
                .setOnCancelListener { handler.cancel() }
                .show()
        }

        override fun onReceivedSslError(
            view: WebView,
            handler: SslErrorHandler,
            error: SslError
        ) {
            handler.cancel()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Error SSL — berhenti")
                .setMessage(
                    "Sertifikat tidak valid untuk ${Uri.parse(error.url).host} (kode ${error.primaryError}). " +
                        "Halaman tidak dimuat. Screenshot ini kalau muncul."
                )
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private inner class SlotChromeClient : WebChromeClient() {
        override fun onShowFileChooser(
            webView: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams
        ): Boolean {
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = callback
            return try {
                startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER)
                true
            } catch (e: Exception) {
                fileChooserCallback = null
                toast("Tidak bisa membuka pemilih file: ${e.message}")
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val wanted = mutableListOf<String>()
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources) {
                wanted.add(Manifest.permission.CAMERA)
            }
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources) {
                wanted.add(Manifest.permission.RECORD_AUDIO)
            }
            val missing = wanted.filter {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) {
                grantWebPermissions(request)
            } else {
                pendingPermission?.deny()
                pendingPermission = request
                requestPermissions(missing.toTypedArray(), REQ_WEB_PERMISSIONS)
            }
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingPermission == request) pendingPermission = null
        }
    }

    private fun grantWebPermissions(request: PermissionRequest) {
        val grant = request.resources.filter { res ->
            when (res) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    checkSelfPermission(Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                else -> false
            }
        }.toTypedArray()
        if (grant.isEmpty()) request.deny() else request.grant(grant)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_WEB_PERMISSIONS) {
            pendingPermission?.let { grantWebPermissions(it) }
            pendingPermission = null
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            val result = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            fileChooserCallback?.onReceiveValue(result)
            fileChooserCallback = null
        }
    }

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("Tidak ada aplikasi untuk membuka: ${Uri.parse(url).host ?: url}")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    @Deprecated("Simple back handling")
    override fun onBackPressed() {
        if (locked) return
        val wv = activeWebView()
        if (!atHome && wv != null && wv.canGoBack()) {
            wv.goBack()
        } else if (!atHome) {
            showHome()
        } else {
            super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        activeWebView()?.onPause()
        // Persist cookies of all slot profiles.
        if (multiProfileSupported) {
            val store = ProfileStore.getInstance()
            slots.forEach { store.getProfile(it.profileName)?.cookieManager?.flush() }
        }
        if (isLockEnabled() && !locked) {
            // Cover content immediately (recents snapshot); it only
            // stays locked if background time exceeds one minute.
            backgroundAtElapsed = SystemClock.elapsedRealtime()
            showLock()
        }
    }

    override fun onResume() {
        super.onResume()
        if (locked && isLockEnabled() && backgroundAtElapsed > 0L) {
            val awayMs = SystemClock.elapsedRealtime() - backgroundAtElapsed
            if (awayMs <= LOCK_AFTER_BACKGROUND_MS) {
                hideLock()
            }
            backgroundAtElapsed = 0L
        }
        if (!locked) {
            activeWebView()?.onResume()
        }
    }

    override fun onDestroy() {
        biometricSignal?.cancel()
        slots.forEach { it.webView?.destroy() }
        super.onDestroy()
    }
}
