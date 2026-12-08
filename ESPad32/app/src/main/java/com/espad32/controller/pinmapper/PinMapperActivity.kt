package com.espad32.controller.pinmapper

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import org.json.JSONArray
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.espad32.controller.R // adjust if your R class lives elsewhere
import com.espad32.controller.UiStyle
import com.espad32.controller.roundedBg

class PinMapperActivity : AppCompatActivity() {

    private lateinit var storage: PinConfigStorage
    private lateinit var customRoleStorage: CustomRoleStorage
    private lateinit var customProfileStorage: CustomProfileStorage
    private var currentProfile: DeviceProfile = Profiles.TRAIN
    private var currentBoardKey: String = Profiles.TRAIN.boardKey
    private var assignments: MutableMap<String, Int?> = mutableMapOf()
    private var customRoles: MutableList<CustomRole> = mutableListOf()
    private var labelOverrides: MutableMap<String, String> = mutableMapOf()
    private var pendingRoleKey: String? = null
    private val logLines = mutableListOf<String>()

    private lateinit var profileTabContainer: LinearLayout
    private lateinit var boardTabContainer: LinearLayout
    private lateinit var boardContainer: LinearLayout
    private lateinit var roleContainer: LinearLayout
    private lateinit var roleSectionLabel: TextView
    private lateinit var boardSectionLabel: TextView
    private lateinit var logText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pin_mapper)

        UiStyle.fitSystemBars(this)
        storage = PinConfigStorage(this)
        customRoleStorage = CustomRoleStorage(this)
        customProfileStorage = CustomProfileStorage(this)

        profileTabContainer = findViewById(R.id.profileTabContainer)
        boardTabContainer = findViewById(R.id.boardTabContainer)
        boardContainer = findViewById(R.id.boardContainer)
        roleContainer = findViewById(R.id.roleContainer)
        roleSectionLabel = findViewById(R.id.roleSectionLabel)
        boardSectionLabel = findViewById(R.id.boardSectionLabel)
        logText = findViewById(R.id.logText)

        findViewById<Button>(R.id.resetButton).setOnClickListener { resetDefaults() }
        findViewById<Button>(R.id.saveButton).setOnClickListener { validateAndSave() }
        findViewById<Button>(R.id.syncFromDeviceButton).setOnClickListener { confirmSyncFromDevice() }
        findViewById<Button>(R.id.addRoleButton).setOnClickListener { showAddRoleDialog() }

        findViewById<Button>(R.id.saveButton).also { UiStyle.pill(it, filled = true) }
        findViewById<Button>(R.id.resetButton).also { UiStyle.pill(it) }
        findViewById<Button>(R.id.syncFromDeviceButton).also { UiStyle.pill(it) }
        findViewById<Button>(R.id.addRoleButton).also { UiStyle.pill(it, selected = false); it.background = UiStyle.shape(this, Color.TRANSPARENT, UiStyle.ACCENT, 2f, 40f) }
        UiStyle.card(logText, 20f, UiStyle.LOG_BG)
        logText.setPadding(UiStyle.dp(this, 14f), UiStyle.dp(this, 14f), UiStyle.dp(this, 14f), UiStyle.dp(this, 14f))

        buildProfileTabs()
        val available = ProfileResolver.allProfiles(this)
        val activeKey = com.espad32.controller.controls.ActiveProfile.get(this, Profiles.TRAIN.key)
        val initial = available.find { it.key == activeKey } ?: available.firstOrNull()
        if (initial != null) {
            loadProfile(initial)
        } else {
            log("No devices exist yet — tap \"+\" to create one.")
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh the device tabs — a device may have been created via
        // the Guided Setup wizard (a separate Activity) since this
        // screen was last shown.
        buildProfileTabs()
    }

    private fun buildProfileTabs() {
        profileTabContainer.removeAllViews()
        ProfileResolver.allProfiles(this).forEach { profile ->
            val tab = Button(this).apply {
                text = profile.displayName
                textSize = 12.5f
                isAllCaps = false
                UiStyle.pill(this, selected = (profile.key == currentProfile.key)); setPadding((18 * resources.displayMetrics.density).toInt(), 0, (18 * resources.displayMetrics.density).toInt(), 0)
                setTextColor(
                    if (profile.key == currentProfile.key) Color.parseColor("#00E5FF")
                    else Color.parseColor("#8FB3C0")
                )
                setOnClickListener { loadProfile(profile) }
                setOnLongClickListener {
                    showManageDeviceDialog(profile)
                    true
                }
            }
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (48 * resources.displayMetrics.density).toInt()).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
            profileTabContainer.addView(tab, params)
        }

        val addTab = Button(this).apply {
            text = "+"
            textSize = 14f
            isAllCaps = false
            UiStyle.pill(this)
            setTextColor(Color.parseColor("#00E5FF"))
            setOnClickListener { showAddDeviceDialog() }
        }
        profileTabContainer.addView(
            addTab,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    // Creates a brand-new device profile with NO built-in roles at all —
    // unlike Train/RC Car, someone building a simple lamp isn't forced
    // into a skeleton meant for a completely different kind of device.
    private fun showAddDeviceDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 0)
        }

        // Guided setup — board → functions → pins → buttons as one
        // continuous flow, for anyone who'd rather not already know
        // to visit Pin Mapper then Controls separately.
        val guidedBtn = Button(this).apply {
            text = "🧭  Guided Setup (recommended)"
            textSize = 12f
            isAllCaps = false
            setBackgroundResource(R.drawable.btn_car_bg)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 44.dp).apply {
                bottomMargin = 8.dp
            }
        }
        container.addView(guidedBtn)

        container.addView(TextView(this).apply {
            text = "— or set up quickly below —"
            setTextColor(Color.parseColor("#8FB3C0"))
            textSize = 11f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 4, 0, 16)
        })

        val nameInput = EditText(this).apply { hint = "Device name (e.g. Lamp)" }
        container.addView(nameInput)

        container.addView(TextView(this).apply {
            text = "Board"
            setPadding(0, 24, 0, 4)
        })
        var selectedBoardKey = Boards.ALL.first().key
        val d0 = resources.displayMetrics.density
        val boardPill = TextView(this).apply {
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(UiStyle.ACCENT)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = (52 * d0).toInt()
            setPadding((18 * d0).toInt(), 0, (14 * d0).toInt(), 0)
            background = UiStyle.shape(this@PinMapperActivity, UiStyle.SELECTED, UiStyle.ACCENT, 2f, 40f)
        }
        fun refreshBoardPill() {
            boardPill.text = "${Boards.byKey(selectedBoardKey).displayName}  ▾"
        }
        refreshBoardPill()
        boardPill.setOnClickListener {
            pickBoardTwoStep(BoardResolver.allBoards(this)) { picked ->
                selectedBoardKey = picked.key
                refreshBoardPill()
            }
        }
        container.addView(boardPill)
        container.addView(Button(this).apply {
            text = "+ Custom board"
            textSize = 12f
            isAllCaps = false
            setOnClickListener {
                showDefineCustomBoardDialog(this@PinMapperActivity) { newBoard ->
                    selectedBoardKey = newBoard.key
                    refreshBoardPill()
                    log("Created custom board \"${newBoard.displayName}\".")
                }
            }
        })

        // Alternative to filling in the form above: paste a profile
        // someone else exported (or one you exported from another
        // install) instead of building it from scratch.
        container.addView(TextView(this).apply {
            text = "— or —"
            setTextColor(Color.parseColor("#8FB3C0"))
            textSize = 11f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 20, 0, 4)
        })
        val importInput = EditText(this).apply {
            hint = "Paste an exported device's JSON here"
            minLines = 3
            gravity = Gravity.TOP
        }
        container.addView(importInput)
        val importBtn = Button(this).apply {
            text = "Import from pasted text"
            textSize = 11f
            isAllCaps = false
        }
        container.addView(importBtn)

        val dialog = AlertDialog.Builder(this)
            .setTitle("New Device")
            .setView(container)
            .setPositiveButton("Create") { _, _ ->
                val name = nameInput.text.toString().ifBlank { "New Device" }
                val created = customProfileStorage.addProfile(name, selectedBoardKey)
                log("Created device \"$name\".")
                loadProfile(
                    DeviceProfile(created.key, created.displayName, created.boardKey, emptyList(), emptyMap())
                )
            }
            .setNegativeButton("Cancel", null)
            .create()

        importBtn.setOnClickListener {
            val text = importInput.text.toString().trim()
            if (text.isEmpty()) {
                log("Paste an exported profile's text first.")
                return@setOnClickListener
            }
            val result = ProfileExportImport.importFromJson(this, text)
            if (result.profile != null) {
                log("Imported \"${result.profile.displayName}\".")
                dialog.dismiss()
                loadProfile(result.profile)
            } else {
                log("Import failed: ${result.error}")
            }
        }

        guidedBtn.setOnClickListener {
            dialog.dismiss()
            startActivity(android.content.Intent(this, DeviceWizardActivity::class.java))
        }

        dialog.show()
    }

    private fun showManageDeviceDialog(profile: DeviceProfile) {
        AlertDialog.Builder(this)
            .setTitle(profile.displayName)
            .setItems(arrayOf("Connection IP", "Export", "Delete")) { _, which ->
                when (which) {
                    0 -> showConnectionIpDialog(profile)
                    1 -> exportDevice(profile)
                    2 -> showDeleteDeviceDialog(profile)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Lets a device profile remember which IP to connect to — e.g.
    // Train might always be its own AP at 192.168.4.1, while a
    // different device lives on the home network at some other
    // address. Just an IP, not WiFi credentials — joining the right
    // network is an OS-level phone setting, not something this app
    // manages; once the phone's already on the right network, the IP
    // is the only thing worth remembering per device.
    private fun showConnectionIpDialog(profile: DeviceProfile) {
        val input = EditText(this).apply {
            hint = "e.g. 192.168.4.1"
            setText(profile.connectionIp ?: "")
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 0)
            addView(TextView(this@PinMapperActivity).apply {
                text = "Which IP should \"${profile.displayName}\" connect to? " +
                    "Leave blank to not remember one for this device."
                textSize = 12f
                setTextColor(Color.parseColor("#8FB3C0"))
                setPadding(0, 0, 0, 16)
            })
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Connection IP")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                customProfileStorage.setConnectionIp(profile.key, input.text.toString().trim())
                log("Connection IP for \"${profile.displayName}\" ${if (input.text.isBlank()) "cleared" else "set to ${input.text}"}.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Shares the profile as JSON via the system share sheet (any app —
    // Drive, email, Bluetooth, "Copy to clipboard" via Files, etc) so
    // it doesn't need Android's storage/file-picker permissions at all
    // for something this small.
    private fun exportDevice(profile: DeviceProfile) {
        val roles = effectiveRolesFor(profile)
        val json = ProfileExportImport.buildExportJson(this, profile, roles)
        val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_SUBJECT, "ESePAD device: ${profile.displayName}")
            putExtra(android.content.Intent.EXTRA_TEXT, json)
        }
        startActivity(android.content.Intent.createChooser(shareIntent, "Export \"${profile.displayName}\""))
        log("Exported \"${profile.displayName}\" (${roles.size} function(s)).")
    }

    // Same merge effectiveRoles() does for the CURRENTLY loaded profile,
    // but for an arbitrary one — export can be triggered for a profile
    // that isn't the one currently open in this screen.
    private fun effectiveRolesFor(profile: DeviceProfile): List<PinRoleDef> {
        return RoleResolver.effectiveRoles(profile, customRoleStorage)
    }

    private fun showDeleteDeviceDialog(profile: DeviceProfile) {
        AlertDialog.Builder(this)
            .setTitle("Delete \"${profile.displayName}\"?")
            .setMessage("This removes the device profile itself. Its functions, pin assignments, and buttons stay stored under this profile's key and would reappear if a profile with the same name were created again — they aren't separately cleaned up yet.")
            .setPositiveButton("Delete") { _, _ ->
                customProfileStorage.deleteProfile(profile.key)
                log("Deleted device \"${profile.displayName}\".")
                val remaining = ProfileResolver.allProfiles(this)
                val fallback = remaining.firstOrNull { it.key != profile.key } ?: remaining.firstOrNull()
                if (fallback != null) {
                    loadProfile(fallback)
                } else {
                    buildProfileTabs()
                    log("No devices left — tap \"+\" to create one.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadProfile(profile: DeviceProfile) {
        currentProfile = profile
        com.espad32.controller.controls.ActiveProfile.set(this, profile.key)
        currentBoardKey = storage.loadSelectedBoard(profile.key, profile.boardKey)
        assignments = storage.load(profile.key, currentBoardKey, profile.defaults)
        customRoles = customRoleStorage.loadCustomRoles(profile.key)
        labelOverrides = customRoleStorage.loadLabelOverrides(profile.key)
        pendingRoleKey = null
        log("Loaded profile \"${profile.displayName}\".")
        buildProfileTabs()
        buildBoardTabs()
        renderBoard()
        renderRoles()
    }

    /**
     * Built-in roles (with any label override applied) plus user-added
     * custom roles, merged into one list — everything else in this
     * Activity should read roles through this instead of
     * currentProfile.roles directly, so custom/renamed functions show
     * up everywhere the built-in ones do.
     */
    private fun effectiveRoles(): List<PinRoleDef> {
        val builtIn = currentProfile.roles.map { r ->
            PinRoleDef(r.key, labelOverrides[r.key] ?: r.label, r.group, r.type)
        }
        val custom = customRoles.map { c -> PinRoleDef(c.key, c.label, c.group, c.type) }
        return builtIn + custom
    }

    // Two-step board picker: a maker menu (with an unfiltered "All") and
    // a board menu listing only that maker's boards.
    private var makerFilter: String = "All"

    private fun makerOf(board: BoardDef): String = board.maker

    private fun availableMakers(all: List<BoardDef>): List<String> {
        val present = all.map { it.maker }.toSet()
        val ordered = Boards.MAKER_ORDER.filter { it in present }
        val rest = present.filter { it !in Boards.MAKER_ORDER }.sorted()
        return listOf("All") + ordered + rest
    }

    private fun buildBoardTabs() {
        boardTabContainer.removeAllViews()
        val d = resources.displayMetrics.density
        val all = BoardResolver.allBoards(this)
        val makers = availableMakers(all)
        if (makerFilter !in makers) makerFilter = "All"
        val current = Boards.byKey(currentBoardKey)

        fun dropdownPill(caption: String, value: String, weight: Float, onClick: () -> Unit): View {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((18 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
                minimumHeight = (56 * d).toInt()
                background = UiStyle.shape(this@PinMapperActivity, UiStyle.SELECTED, UiStyle.ACCENT, 2f, 40f)
                setOnClickListener { onClick() }
            }
            box.addView(TextView(this).apply {
                text = caption.uppercase()
                textSize = 10.5f
                letterSpacing = 0.1f
                setTextColor(UiStyle.LABEL)
            })
            box.addView(TextView(this).apply {
                text = "$value  ▾"
                textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(UiStyle.ACCENT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            return box.also {
                boardTabContainer.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                    marginEnd = (8 * d).toInt()
                })
            }
        }

        dropdownPill("Maker", makerFilter, 0.8f) {
            showChoiceDialog(
                title = "Board maker",
                subtitle = "Pick a maker to narrow the board list, or All to see every board",
                items = makers.map { m ->
                    val count = if (m == "All") all.size else all.count { it.maker == m }
                    Triple(m, "$count board${if (count == 1) "" else "s"}", m == makerFilter)
                }
            ) { picked ->
                makerFilter = picked
                buildBoardTabs()
                // Jump straight into the board list when a maker has more
                // than one board and the current board isn't one of them.
                val inFilter = all.filter { picked == "All" || it.maker == picked }
                if (picked != "All" && inFilter.none { it.key == currentBoardKey }) {
                    if (inFilter.size == 1) switchBoard(inFilter[0]) else showBoardChoice(all)
                }
            }
        }
        dropdownPill("Board", current.displayName, 1.4f) { showBoardChoice(all) }
    }

    private fun showBoardChoice(all: List<BoardDef>) {
        val boards = all.filter { makerFilter == "All" || it.maker == makerFilter }
        showChoiceDialog(
            title = if (makerFilter == "All") "Board" else "$makerFilter boards",
            subtitle = "Choose the board this device runs on",
            items = boards.map { b ->
                Triple(b.displayName, if (makerFilter == "All") b.maker else "${b.allPins().count { it.gpio != null }} GPIO", b.key == currentBoardKey)
            }
        ) { picked ->
            boards.find { it.displayName == picked }?.let { switchBoard(it) }
        }
    }

    /** Maker menu then board menu, for screens that just need "pick a board". */
    private fun pickBoardTwoStep(all: List<BoardDef>, onPicked: (BoardDef) -> Unit) {
        val makers = availableMakers(all)
        showChoiceDialog(
            title = "Board maker",
            subtitle = "Pick a maker, or All to see every board",
            items = makers.map { m ->
                val count = if (m == "All") all.size else all.count { it.maker == m }
                Triple(m, "$count board${if (count == 1) "" else "s"}", false)
            }
        ) { maker ->
            val boards = all.filter { maker == "All" || it.maker == maker }
            showChoiceDialog(
                title = if (maker == "All") "Board" else "$maker boards",
                subtitle = "Choose the board this device runs on",
                items = boards.map { Triple(it.displayName, if (maker == "All") it.maker else "${it.allPins().count { p -> p.gpio != null }} GPIO", false) }
            ) { name -> boards.find { it.displayName == name }?.let(onPicked) }
        }
    }

    /** Generic big-tap-target list chooser (title, subtitle, rows of label/sub/selected). */
    private fun showChoiceDialog(
        title: String,
        subtitle: String,
        items: List<Triple<String, String, Boolean>>,
        onPick: (String) -> Unit
    ) {
        val d = resources.displayMetrics.density
        val dialog = AlertDialog.Builder(this).create()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (20 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
            UiStyle.card(this, 28f)
        }
        col.addView(TextView(this).apply {
            text = title; textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(UiStyle.TEXT)
        })
        col.addView(TextView(this).apply {
            text = subtitle; textSize = 13.5f
            setTextColor(UiStyle.MUTED)
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.forEach { (label, sub, selected) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56 * d).toInt()
                setPadding((20 * d).toInt(), 0, (20 * d).toInt(), 0)
                if (selected) UiStyle.pill(this, selected = true)
                else background = UiStyle.shape(this@PinMapperActivity, UiStyle.SURFACE_HI, UiStyle.BORDER_HI, 1f, 22f)
                setOnClickListener { dialog.dismiss(); onPick(label) }
            }
            row.addView(TextView(this).apply {
                text = label; textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(if (selected) UiStyle.ACCENT else UiStyle.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = if (selected) "Selected ✓" else sub
                textSize = 12.5f
                setTextColor(UiStyle.MUTED)
            })
            list.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * d).toInt() })
        }
        col.addView(
            android.widget.ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        col.addView(TextView(this).apply {
            text = "Cancel"; textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(UiStyle.ON_ACCENT)
            minHeight = (52 * d).toInt()
            UiStyle.pill(this, filled = true)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })

        dialog.setView(col)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.82f).toInt()
        )
    }

    private fun switchBoard(board: BoardDef) {
        if (board.key == currentBoardKey) return

        currentBoardKey = board.key
        storage.saveSelectedBoard(currentProfile.key, board.key)

        // Pull in whatever was previously saved for this profile+board combo
        // (if any), then drop any assignment that no longer resolves to a
        // real, usable pin on the new board rather than silently keeping a
        // stale GPIO number that may mean something completely different.
        val loaded = storage.load(currentProfile.key, board.key, emptyMap())
        val dropped = mutableListOf<String>()

        effectiveRoles().forEach { role ->
            val existingGpio = assignments[role.key]
            val carriedGpio = loaded[role.key]
            when {
                carriedGpio != null -> assignments[role.key] = carriedGpio
                existingGpio != null && board.findByGpio(existingGpio)?.status.let {
                    it == PinStatus.AVAILABLE || it == PinStatus.STRAPPING || it == PinStatus.UART
                } -> {
                    // Same GPIO number happens to exist and be usable on the
                    // new board too — keep it as a convenience default.
                }
                else -> {
                    if (existingGpio != null) dropped.add(role.label)
                    assignments[role.key] = null
                }
            }
        }

        pendingRoleKey = null
        log("Switched to board \"${board.displayName}\".")
        if (dropped.isNotEmpty()) {
            log("Cleared ${dropped.size} assignment(s) not valid on this board: ${dropped.joinToString()}")
        }
        buildBoardTabs()
        renderBoard()
        renderRoles()
    }

    private fun resetDefaults() {
        currentBoardKey = currentProfile.boardKey
        storage.saveSelectedBoard(currentProfile.key, currentBoardKey)
        // "Reset defaults" only applies to built-in roles (that's what
        // Profiles.TRAIN/RC_CAR.defaults actually describes) — custom
        // roles have no firmware default, so their assignments are left
        // exactly as they were rather than getting wiped.
        val customAssignments = customRoles.associate { it.key to assignments[it.key] }
        assignments = currentProfile.defaults.mapValues { it.value as Int? }.toMutableMap()
        assignments.putAll(customAssignments)
        pendingRoleKey = null
        log("Reset built-in roles to firmware defaults (board: ${Boards.byKey(currentBoardKey).displayName}).")
        buildBoardTabs()
        renderBoard()
        renderRoles()
    }

    private fun renderBoard() {
        boardContainer.removeAllViews()
        val board = Boards.byKey(currentBoardKey)
        boardSectionLabel.text = "TAP ANY PIN TO CHOOSE ITS FUNCTION — ${board.displayName.uppercase()}"
        UiStyle.card(boardContainer, 24f)

        val assignedMap = assignments.entries
            .filter { it.value != null }
            .associate { it.value!! to (effectiveRoles().find { r -> r.key == it.key }?.label ?: it.key) }
        val tapHandler: (BoardPin) -> Unit = { pin ->
            if (pin.gpio != null) {
                if (pendingRoleKey != null && pin.status != PinStatus.INPUT_ONLY) onPinTapped(pin)
                else if (pendingRoleKey == null) showPinMenu(pin)
            }
        }
        val fullWidth = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )

        // Boards with a manufacturer SVG pinout use it; if it fails to load,
        // fall back to the drawn diagram below.
        if (board.diagram != null) {
            val svgView = SvgPinoutView(this).apply {
                this.board = board
                assigned = assignedMap
                selecting = pendingRoleKey != null
                onPinTap = tapHandler
            }
            if (svgView.load()) {
                boardContainer.addView(svgView, fullWidth)
                boardContainer.addView(buildLegend())
                if (board.diagram.credit.isNotBlank()) boardContainer.addView(TextView(this).apply {
                    text = board.diagram.credit
                    textSize = 11f
                    setTextColor(Color.parseColor("#8FB3C0"))
                    setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
                })
                return
            }
        }

        val view = PinoutView(this).apply {
            this.board = board
            assigned = assignedMap
            selecting = pendingRoleKey != null
            onPinTap = tapHandler
        }
        boardContainer.addView(view, fullWidth)
        boardContainer.addView(buildLegend())
    }

    private fun buildLegend(): View {
        val items = listOf(
            "#00E5FF" to "In use", "#E3A458" to "Boot pin", "#3FBF7F" to "Free GPIO",
            "#5F7F8C" to "Input only", "#B58CFF" to "USB serial", "#C96A6A" to "Power / reset"
        )
        val d = resources.displayMetrics.density
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 2
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        items.forEach { (hex, name) ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
            }
            val dot = View(this).apply {
                background = UiStyle.shape(this@PinMapperActivity, Color.TRANSPARENT, Color.parseColor(hex), 2.5f, 8f)
            }
            cell.addView(dot, LinearLayout.LayoutParams((14 * d).toInt(), (14 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
            cell.addView(TextView(this).apply {
                text = name
                textSize = 12.5f
                setTextColor(Color.parseColor("#B7D4DD"))
            })
            grid.addView(cell, android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            ).apply { width = 0 })
        }
        return grid
    }

    private fun onPinTapped(pin: BoardPin) {
        val roleKey = pendingRoleKey ?: return
        val gpio = pin.gpio ?: return
        assignGpioToRole(roleKey, gpio)
    }

    /**
     * Single source of truth for "assign this GPIO to this role" —
     * used by both tapping a pin on the board diagram (pendingRoleKey
     * flow) and the per-row GPIO dropdown. Keeping this in one place
     * means both paths handle validation, bumping another role that
     * already holds the pin, and logging identically rather than two
     * slightly-different implementations drifting apart over time.
     *
     * newGpio == null means "unassign" (used by the dropdown's
     * "Unassigned" option — tapping the board diagram has no
     * equivalent for this, since there's no "empty" pin to tap).
     */
    private fun assignGpioToRole(roleKey: String, newGpio: Int?) {
        val roleLabel = effectiveRoles().find { it.key == roleKey }?.label ?: roleKey
        val roleType = effectiveRoles().find { it.key == roleKey }?.type ?: RoleType.DIGITAL_OUTPUT

        if (newGpio == null) {
            assignments[roleKey] = null
            log("\"$roleLabel\" unassigned.")
            pendingRoleKey = if (pendingRoleKey == roleKey) null else pendingRoleKey
            renderBoard()
            renderRoles()
            return
        }

        val board = Boards.byKey(currentBoardKey)
        val pin = board.findByGpio(newGpio)
        if (pin == null) {
            log("NACK — GPIO $newGpio isn't on this board.")
            return
        }

        val result = PinValidation.canAssign(pin, roleType, board.adc1Pins)
        if (!result.ok) {
            log("NACK — GPIO $newGpio rejected: ${result.reason}")
            return
        }

        // Clear any other role currently holding this GPIO — and say so
        // clearly, since bumping a required built-in role will block
        // Validate & Save until it's reassigned somewhere else.
        assignments.entries.find { it.value == newGpio && it.key != roleKey }?.let { bumped ->
            assignments[bumped.key] = null
            val bumpedLabel = effectiveRoles().find { it.key == bumped.key }?.label ?: bumped.key
            val isCustom = customRoles.any { it.key == bumped.key }
            if (isCustom) {
                log("\"$bumpedLabel\" is now unassigned.")
            } else {
                log("\"$bumpedLabel\" is now unassigned — it's required, so you'll need to give it a new pin before you can Validate & Save.")
            }
        }
        assignments[roleKey] = newGpio

        if (PinValidation.isRisky(pin)) {
            log("GPIO $newGpio assigned to \"$roleLabel\" — ${pin.status?.displayLabel?.lowercase()}.")
        } else {
            log("GPIO $newGpio assigned to \"$roleLabel\".")
        }

        pendingRoleKey = null
        renderBoard()
        renderRoles()
    }

    private fun renderRoles() {
        roleSectionLabel.text = pendingRoleKey?.let {
            "TAP A PIN FOR \"${effectiveRoles().find { r -> r.key == it }?.label?.uppercase()}\""
        } ?: "FUNCTIONS"

        roleContainer.removeAllViews()
        effectiveRoles().groupBy { it.group }.forEach { (group, roles) ->
            val groupLabel = TextView(this).apply {
                text = group.uppercase()
                textSize = 10.5f
                setTextColor(Color.parseColor("#00E5FF"))
                setPadding(0, 12, 0, 6)
            }
            roleContainer.addView(groupLabel)

            roles.forEach { role ->
                roleContainer.addView(buildRoleRow(role))
            }
        }
    }

    private fun buildRoleRow(role: PinRoleDef): View {
        val gpio = assignments[role.key]
        val isPending = pendingRoleKey == role.key

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 20, 24, 20)
            minimumHeight = (64 * resources.displayMetrics.density).toInt()
            roundedBg(
                Color.parseColor(if (isPending) "#003850" else "#0E2230")
            )
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.bottomMargin = 6
            layoutParams = params
            setOnClickListener {
                pendingRoleKey = if (pendingRoleKey == role.key) null else role.key
                renderBoard()
                renderRoles()
            }
        }

        // Custom roles get a visible delete icon — relying on a hidden
        // long-press alone made deletion undiscoverable. Built-in roles
        // stay long-press-to-rename only (they can't be deleted). Placed
        // on the left, ahead of the function name, so it doesn't get
        // confused with the pin-clearing button on the right.
        val isCustom = customRoles.any { it.key == role.key }
        if (isCustom) {
            val deleteBtn = TextView(this).apply {
                text = "🗑"
                textSize = 14f
                setPadding(0, 0, 24, 0)
                setOnClickListener {
                    // Don't let this bubble up to the row's own click
                    // listener (which toggles pin-assignment mode).
                    showEditRoleDialog(role)
                }
            }
            row.addView(deleteBtn)
        }

        val nameView = TextView(this).apply {
            text = role.label
            setTextColor(Color.parseColor("#E6F4F8"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(nameView)

        // Options: every GPIO on the current board that's actually valid
        // for this role's type — same filter (PinValidation.canAssign)
        // the board-diagram tap flow uses, so the dropdown can never
        // offer a pin tapping would have rejected. Risky-but-allowed
        // pins (strapping/UART) are marked the same way the board
        // diagram marks them. No "Unassigned" entry here — clearing a
        // pin is the dedicated ✕ button below, not a dropdown choice.
        val board = Boards.byKey(currentBoardKey)
        val options = mutableListOf<Pair<String, Int?>>().apply {
            if (gpio == null) {
                // Placeholder only shown while nothing is assigned yet —
                // not a selectable "clear" action, just what the
                // dropdown displays before a real pin is chosen.
                add("— Select GPIO —" to null)
            }
            board.allPins().forEach { pin ->
                val pinGpio = pin.gpio ?: return@forEach
                if (PinValidation.canAssign(pin, role.type, board.adc1Pins).ok) {
                    val label = if (PinValidation.isRisky(pin)) "GPIO $pinGpio ⚠" else "GPIO $pinGpio"
                    add(label to pinGpio)
                }
            }
            // Guarantee the currently-assigned pin is always shown, even
            // in the unlikely case it wouldn't pass today's validation
            // (e.g. board was switched since it was assigned) — the
            // dropdown should always be able to reflect real state.
            if (gpio != null && none { it.second == gpio }) {
                add("GPIO $gpio" to gpio)
            }
        }

        val pillView = TextView(this).apply {
            val risky = gpio != null && board.findByGpio(gpio)?.let { PinValidation.isRisky(it) } == true
            text = (if (gpio != null) "GPIO $gpio${if (risky) " ⚠" else ""}" else "Select GPIO") + "  ▾"
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minHeight = (44 * resources.displayMetrics.density).toInt()
            setPadding((18 * resources.displayMetrics.density).toInt(), 0, (14 * resources.displayMetrics.density).toInt(), 0)
            setTextColor(Color.parseColor(if (gpio == null) "#8FB3C0" else if (risky) "#E3A458" else "#00E5FF"))
            if (gpio == null) UiStyle.pill(this, dashed = true)
            else if (risky) UiStyle.pill(this, warn = true)
            else { background = UiStyle.shape(this@PinMapperActivity, UiStyle.SURFACE_HI, UiStyle.BORDER_HI, 1f, 40f) }
            setOnClickListener { showGpioPicker(role, options, gpio) }
        }
        row.addView(pillView)

        // Dedicated "clear this pin" button — replaces the delete icon's
        // old spot on the right. Only shown once something's actually
        // assigned (nothing to clear otherwise).
        if (gpio != null) {
            val clearBtn = TextView(this).apply {
                text = "✕"
                textSize = 14f
                setTextColor(Color.parseColor("#8FB3C0"))
                setPadding(24, 0, 0, 0)
                setOnClickListener {
                    assignGpioToRole(role.key, null)
                }
            }
            row.addView(clearBtn)
        }

        row.setOnLongClickListener {
            showEditRoleDialog(role)
            true
        }
        return row
    }

    /** Pin-first menu: tap a pin on the diagram, choose which function lives there. */
    private fun showPinMenu(pin: BoardPin) {
        val gpio = pin.gpio ?: return
        val d = resources.displayMetrics.density
        val board = Boards.byKey(currentBoardKey)
        val dialog = AlertDialog.Builder(this).create()
        val here = assignments.entries.find { it.value == gpio }?.key
        val roles = effectiveRoles().filter { PinValidation.canAssign(pin, it.type, board.adc1Pins).ok }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (20 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
            UiStyle.card(this, 28f)
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "GPIO $gpio${if (PinValidation.isRisky(pin)) " ⚠" else ""}"
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(UiStyle.TEXT)
        })
        titleCol.addView(TextView(this).apply {
            text = if (roles.isEmpty()) "${pin.status?.displayLabel ?: "This pin"} — no function in this profile can use it."
                   else "Choose what this pin does" + (pin.status?.takeIf { PinValidation.isRisky(pin) }?.let { " · ${it.displayLabel}" } ?: "")
            textSize = 13.5f
            setTextColor(if (PinValidation.isRisky(pin)) UiStyle.WARN else UiStyle.MUTED)
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        })
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = TextView(this).apply {
            text = "✕"; textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(UiStyle.TEXT)
            background = UiStyle.shape(this@PinMapperActivity, UiStyle.SURFACE_HI, UiStyle.BORDER_HI, 1f, 22f)
            contentDescription = "Close"
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(closeBtn, LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()).apply { leftMargin = (8 * d).toInt() })
        col.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun item(title: String, sub: String, kind: Int, onClick: () -> Unit) {
            val v = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56 * d).toInt()
                setPadding((20 * d).toInt(), 0, (20 * d).toInt(), 0)
                when (kind) {
                    1 -> UiStyle.pill(this, selected = true)
                    2 -> background = UiStyle.shape(this@PinMapperActivity, Color.TRANSPARENT, Color.parseColor("#5F7F8C"), 1f, 22f, dashed = true)
                    else -> background = UiStyle.shape(this@PinMapperActivity, UiStyle.SURFACE_HI, UiStyle.BORDER_HI, 1f, 22f)
                }
                setOnClickListener { dialog.dismiss(); onClick() }
            }
            v.addView(TextView(this).apply {
                text = title; textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(if (kind == 1) UiStyle.ACCENT else if (kind == 2) UiStyle.MUTED else UiStyle.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            v.addView(TextView(this).apply { text = sub; textSize = 12.5f; setTextColor(UiStyle.MUTED) })
            list.addView(v, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * d).toInt() })
        }
        roles.forEach { r ->
            val elsewhere = assignments[r.key]
            val sub = when {
                r.key == here -> "Selected ✓"
                elsewhere != null -> "on GPIO $elsewhere · moves here"
                else -> "not placed"
            }
            item(r.label, sub, if (r.key == here) 1 else 0) { if (r.key != here) assignGpioToRole(r.key, gpio) }
        }
        if (here != null) item("Clear this pin", "", 2) { assignGpioToRole(here, null) }

        col.addView(
            android.widget.ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        dialog.setView(col)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
    }

    /** Big-tap-target GPIO chooser; replaces the old tiny spinner dropdown. */
    private fun showGpioPicker(role: PinRoleDef, options: List<Pair<String, Int?>>, current: Int?) {
        val d = resources.displayMetrics.density
        val board = Boards.byKey(currentBoardKey)
        val holder = assignments.entries.filter { it.value != null }.associate { it.value!! to it.key }
        val dialog = AlertDialog.Builder(this).create()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (20 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
            UiStyle.card(this, 28f)
        }
        col.addView(TextView(this).apply {
            text = role.label
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(UiStyle.TEXT)
        })
        col.addView(TextView(this).apply {
            text = "Choose a GPIO pin on the ${board.displayName}"
            textSize = 13.5f
            setTextColor(UiStyle.MUTED)
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        options.filter { it.second != null }.forEach { (label, g) ->
            val pin = board.findByGpio(g!!)
            val risky = pin != null && PinValidation.isRisky(pin)
            val usedBy = holder[g]?.takeIf { it != role.key }?.let { k -> effectiveRoles().find { it.key == k }?.label ?: k }
            val selected = g == current
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56 * d).toInt()
                setPadding((20 * d).toInt(), 0, (20 * d).toInt(), 0)
                when {
                    selected -> UiStyle.pill(this, selected = true)
                    risky -> UiStyle.pill(this, warn = true)
                    else -> background = UiStyle.shape(this@PinMapperActivity, UiStyle.SURFACE_HI, UiStyle.BORDER_HI, 1f, 22f)
                }
                setOnClickListener { dialog.dismiss(); if (!selected) assignGpioToRole(role.key, g) }
            }
            item.addView(TextView(this).apply {
                text = label
                textSize = 17f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(if (selected) UiStyle.ACCENT else if (risky) UiStyle.WARN else UiStyle.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            item.addView(TextView(this).apply {
                text = when {
                    selected -> "Selected ✓"
                    usedBy != null -> "in use · $usedBy"
                    risky -> "boot pin"
                    else -> "free"
                }
                textSize = 12.5f
                setTextColor(if (usedBy != null) UiStyle.MUTED else if (risky) UiStyle.WARN else UiStyle.MUTED)
            })
            list.addView(item, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * d).toInt() })
        }
        col.addView(
            android.widget.ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        col.addView(TextView(this).apply {
            text = "Cancel"
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(UiStyle.ON_ACCENT)
            minHeight = (52 * d).toInt()
            UiStyle.pill(this, filled = true)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })

        dialog.setView(col)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.82f).toInt()
        )
    }

    private fun showAddRoleDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 0)
        }
        val labelInput = EditText(this).apply { hint = "Function label (e.g. LED)" }
        container.addView(labelInput)

        val groupLabel = TextView(this).apply {
            text = "Group (optional)"
            setPadding(0, 24, 0, 4)
        }
        container.addView(groupLabel)
        val groupInput = EditText(this).apply {
            hint = "e.g. Lights"
            setText("Custom")
        }
        container.addView(groupInput)

        val typeLabel = TextView(this).apply {
            text = "Type"
            setPadding(0, 24, 0, 4)
        }
        container.addView(typeLabel)

        var selectedType = RoleType.DIGITAL_OUTPUT
        val typeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val typeButtons = mutableMapOf<RoleType, Button>()
        fun highlightSelected() {
            typeButtons.forEach { (t, btn) ->
                if (t == selectedType) {
                    btn.setBackgroundColor(Color.parseColor("#123B4C"))
                    btn.setTextColor(Color.parseColor("#00E5FF"))
                } else {
                    btn.setBackgroundColor(Color.TRANSPARENT)
                    btn.setTextColor(Color.parseColor("#8FB3C0"))
                }
            }
        }

        val digitalBtn = Button(this).apply {
            text = "On/Off"
            textSize = 11f
            isAllCaps = false
            setOnClickListener { selectedType = RoleType.DIGITAL_OUTPUT; highlightSelected() }
        }
        val pwmBtn = Button(this).apply {
            text = "PWM (0-255)"
            textSize = 11f
            isAllCaps = false
            setOnClickListener { selectedType = RoleType.PWM_OUTPUT; highlightSelected() }
        }
        val analogBtn = Button(this).apply {
            text = "Analog In"
            textSize = 11f
            isAllCaps = false
            setOnClickListener { selectedType = RoleType.ANALOG_INPUT; highlightSelected() }
        }
        val servoBtn = Button(this).apply {
            text = "Servo"
            textSize = 11f
            isAllCaps = false
            setOnClickListener { selectedType = RoleType.SERVO; highlightSelected() }
        }
        val audioBtn = Button(this).apply {
            text = "Audio Signal"
            textSize = 11f
            isAllCaps = false
            setOnClickListener { selectedType = RoleType.AUDIO_SIGNAL; highlightSelected() }
        }
        typeButtons[RoleType.DIGITAL_OUTPUT] = digitalBtn
        typeButtons[RoleType.PWM_OUTPUT] = pwmBtn
        typeButtons[RoleType.ANALOG_INPUT] = analogBtn
        typeButtons[RoleType.SERVO] = servoBtn
        typeButtons[RoleType.AUDIO_SIGNAL] = audioBtn
        typeRow.addView(digitalBtn)
        typeRow.addView(pwmBtn)
        typeRow.addView(analogBtn)
        typeRow.addView(servoBtn)
        typeRow.addView(audioBtn)
        container.addView(typeRow)
        highlightSelected()

        // Servo now genuinely supported — real angle control (SETA,
        // 0-180 degrees) via the ESP32Servo library, not just PWM duty
        // reinterpreted as an angle. See PIN_MAPPER_ROADMAP.md.
        //
        // Audio Signal — first real test of a driver-based role type,
        // not simple GPIO at all (see audio_signal.h on the firmware
        // side). No pin to pick for this one; it plays ONE fixed
        // embedded test tone (not a real train whistle recording yet)
        // over I2S. Auto-assigned to a placeholder pin value below,
        // since there's currently only one clip and asking the user to
        // "pick a GPIO" for it would be confusing and meaningless.
        val currentAdc1Pins = Boards.byKey(currentBoardKey).adc1Pins.sorted().joinToString("/")
        val noteText = TextView(this).apply {
            text = "On/Off backs a toggle button in Controls. PWM backs a slider " +
                "(0-255). Servo backs a slider too, but 0-180 degrees, sent as a " +
                "real angle command. Analog In reads a live voltage — e.g. battery " +
                "level via your own voltage divider — and can only go on an ADC1 " +
                "pin ($currentAdc1Pins on this board, marked available in the diagram above). " +
                "Audio Signal plays a fixed embedded test tone over I2S (BCLK/LRCLK/DIN " +
                "are firmware-fixed, not assignable here) — no real pin to pick, so none is shown."
            textSize = 11f
            setTextColor(Color.parseColor("#8FB3C0"))
            setPadding(0, 20, 0, 0)
        }
        container.addView(noteText)

        AlertDialog.Builder(this)
            .setTitle("Add Function")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val label = labelInput.text.toString().ifBlank { "New Function" }
                val group = groupInput.text.toString().ifBlank { "Custom" }
                val existingKeys = effectiveRoles().map { it.key }.toSet()
                val key = customRoleStorage.slugify(label, existingKeys)

                customRoles.add(CustomRole(key, label, group, selectedType))
                customRoleStorage.saveCustomRoles(currentProfile.key, customRoles)
                log("Added function \"$label\".")

                if (selectedType == RoleType.AUDIO_SIGNAL) {
                    // No real pin to pick — auto-assign the placeholder
                    // value immediately (see the note above and
                    // audio_signal.h: this is really a clip index, not
                    // a GPIO, and there's only clip 0 right now).
                    assignGpioToRole(key, 0)
                }

                renderRoles()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditRoleDialog(role: PinRoleDef) {
        val isCustom = customRoles.any { it.key == role.key }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 0)
        }
        val labelInput = EditText(this).apply { setText(role.label) }
        container.addView(labelInput)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (isCustom) "Edit Function" else "Rename Function")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val newLabel = labelInput.text.toString().ifBlank { role.label }
                if (isCustom) {
                    val idx = customRoles.indexOfFirst { it.key == role.key }
                    if (idx >= 0) {
                        customRoles[idx] = customRoles[idx].copy(label = newLabel)
                        customRoleStorage.saveCustomRoles(currentProfile.key, customRoles)
                    }
                } else {
                    labelOverrides[role.key] = newLabel
                    customRoleStorage.saveLabelOverrides(currentProfile.key, labelOverrides)
                }
                log("Renamed function to \"$newLabel\".")
                renderRoles()
                renderBoard()
            }
            .setNegativeButton("Cancel", null)

        // Built-in roles (motor_dir_a, etc) can be renamed but not
        // deleted — their key is what firmware/storage actually keys
        // on, and other profile logic assumes they exist.
        if (isCustom) {
            builder.setNeutralButton("Delete") { _, _ ->
                customRoles.removeAll { it.key == role.key }
                customRoleStorage.saveCustomRoles(currentProfile.key, customRoles)
                assignments.remove(role.key)
                pendingRoleKey = if (pendingRoleKey == role.key) null else pendingRoleKey
                log("Deleted function \"${role.label}\".")
                renderRoles()
                renderBoard()
            }
        }
        builder.show()
    }

    private fun validateAndSave() {
        val unassigned = effectiveRoles().filter { assignments[it.key] == null }
        if (unassigned.isNotEmpty()) {
            log("NACK — ${unassigned.size} role(s) unassigned: ${unassigned.joinToString { it.label }}")
            return
        }

        val dupes = PinValidation.findDuplicates(assignments)
        if (dupes.isNotEmpty()) {
            log("NACK — GPIO(s) assigned to more than one role: ${dupes.joinToString()}")
            return
        }

        storage.save(currentProfile.key, currentBoardKey, assignments)
        val payload = storage.buildPayload(currentProfile, assignments, effectiveRoles())
        log("Saved locally for board \"${Boards.byKey(currentBoardKey).displayName}\".")
        log("Sending to device...")

        com.espad32.controller.controls.DeviceCommand.sendRaw(payload.toString()) { response ->
            when {
                response == null -> log("No response from device (check connection).")
                response.startsWith("VALIDATION OK") -> {
                    log("Device confirmed: $response")
                    maybeSetDefaultDeviceName()
                }
                response.startsWith("NACK") -> log("Device rejected config: $response")
                else -> log("Device response: $response")
            }
        }
    }

    // If the device has never had a name explicitly set, defaults it to
    // this profile's display name — a novice user gets a meaningful
    // discovery name (e.g. "Train" instead of a generic fallback)
    // without ever needing to find the Settings/web UI name field at
    // all. Checks the RAW stored name first (see the matching firmware
    // fix — CMD_GET_NAME now returns the actual stored value, not a
    // display-with-fallback version) so a name someone genuinely set
    // is never silently overwritten, even if it happens to differ from
    // the current profile's display name.
    private fun maybeSetDefaultDeviceName() {
        com.espad32.controller.controls.DeviceCommand.sendRaw("CMD_GET_NAME\n") { nameResponse ->
            val currentName = nameResponse?.substringAfter("CMD_NAME#", "")?.trim() ?: ""
            if (currentName.isBlank()) {
                com.espad32.controller.controls.DeviceCommand.sendSetDeviceName(currentProfile.displayName) { setResponse ->
                    if (setResponse?.startsWith("CMD_NAME#") == true) {
                        log("Device name defaulted to \"${currentProfile.displayName}\".")
                    }
                }
            }
        }
    }

    private fun log(message: String) {
        logLines.add(0, message)
        if (logLines.size > 8) logLines.removeAt(logLines.size - 1)
        logText.text = logLines.joinToString("\n")
    }

    // ── Sync from Device ────────────────────────────────────────────────
    // The reverse direction of Validate & Save — pulls whatever's
    // currently on the device (e.g. created via its own web UI, a
    // separate way to add functions this app has no other way of
    // learning about) into this phone's local storage for the active
    // profile. Deliberately a one-way REPLACE, not a live merge — same
    // spirit as a git pull, not real-time bidirectional sync. Confirmed
    // explicitly before doing anything, since it overwrites local state.
    private fun confirmSyncFromDevice() {
        AlertDialog.Builder(this)
            .setTitle("Sync from Device?")
            .setMessage(
                "This replaces \"${currentProfile.displayName}\"'s functions and pin " +
                "assignments on THIS PHONE with whatever's currently saved on the " +
                "device itself — including anything created through the device's own " +
                "web UI. Anything only saved locally on the phone (and not also on the " +
                "device) will be lost. This does not touch the device — only pulls " +
                "from it."
            )
            .setPositiveButton("Sync") { _, _ -> performSyncFromDevice() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun performSyncFromDevice() {
        log("Requesting config from device...")
        com.espad32.controller.controls.DeviceCommand.sendGetConfig { response ->
            if (response == null) {
                log("No response from device (check connection).")
                return@sendGetConfig
            }
            try {
                val arr = JSONArray(response)
                val syncedRoles = mutableListOf<CustomRole>()
                val syncedAssignments = mutableMapOf<String, Int?>()

                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val key = o.getString("role")
                    val label = o.optString("label", key)
                    val typeStr = o.optString("type", "DIGITAL_OUTPUT")
                    val type = try { RoleType.valueOf(typeStr) } catch (e: Exception) { RoleType.DIGITAL_OUTPUT }
                    val gpio = o.getInt("gpio")

                    syncedRoles.add(CustomRole(key, label, "Custom", type))
                    syncedAssignments[key] = gpio
                }

                customRoleStorage.saveCustomRoles(currentProfile.key, syncedRoles)
                storage.save(currentProfile.key, currentBoardKey, syncedAssignments)

                log("Synced ${syncedRoles.size} function(s) from device.")
                loadProfile(currentProfile) // refresh the screen with synced state
            } catch (e: Exception) {
                log("Sync failed — couldn't parse device response: ${e.message}")
            }
        }
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()
}
