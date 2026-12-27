package com.igino.twophones

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.content.pm.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.util.Base64
import android.net.wifi.WifiManager
import android.net.wifi.p2p.*
import android.os.*
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.drawerlayout.widget.DrawerLayout
import java.io.IOException
import java.net.*
import java.util.*
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.abs
import kotlin.system.exitProcess

class MainActivity : AppCompatActivity() {

    private val MY_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    private val NAME = "TwoPhones"

    private lateinit var bluetoothAdapter: BluetoothAdapter
    private lateinit var wifiP2pManager: WifiP2pManager
    private lateinit var wifiChannel: WifiP2pManager.Channel
    private var multicastLock: WifiManager.MulticastLock? = null

    private var isWifiMode = false
    private var wifiServerThread: WifiServerThread? = null
    @Volatile private var wifiServerSocket: ServerSocket? = null
    @Volatile private var lanPeerIp: String? = null
    @Volatile private var currentLanThread: LanUdpThread? = null
    @Volatile private var lanSessionId: String? = null
    @Volatile private var lastLanSeqReceived = -1
    @Volatile private var udpReceiverRunning = false
    private val discoveredLanDevices = Collections.synchronizedMap(mutableMapOf<String, String>())
    private var udpDiscoveryThread: Thread? = null

    private val wifiReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                val ni = intent.getParcelableExtra<android.net.NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                if (ni?.isConnected == true) {
                    wifiP2pManager.requestConnectionInfo(wifiChannel) { info ->
                        if (info.groupFormed && info.groupOwnerAddress != null) {
                            if (info.isGroupOwner) {
                                if (wifiServerThread == null) { wifiServerThread = WifiServerThread(); wifiServerThread?.start() }
                            } else {
                                WifiConnectThread(info.groupOwnerAddress.hostAddress).start()
                            }
                        }
                    }
                }
            }
        }
    }

    private lateinit var mainLayout: ConstraintLayout
    private lateinit var bottomBar: View
    private lateinit var drawerLayout: DrawerLayout
    private lateinit var menuScroll: ScrollView
    private lateinit var menuPanel: LinearLayout
    private lateinit var btnMainMenu: Button
    private lateinit var btnMic: Button
    private var voiceRecorder: MediaRecorder? = null
    private var voicePlayer: MediaPlayer? = null
    private var isRecordingVoice = false
    private val incomingVoiceChunks = mutableMapOf<Int, String>()
    private var incomingVoiceTotal = -1
    private var incomingVoiceEnded = false
    private var expandedMenuSection: String? = null
    private val connectedThreads = Collections.synchronizedList(mutableListOf<ThreadInterface>())
    private var serverThread: AcceptThread? = null

    interface ThreadInterface {
        fun write(b: ByteArray)
        fun cancel()
    }

    private var screenWidth = 0
    private var screenHeight = 0
    private var currentGame: String? = null

    // Navi
    private var naviView: NaviView? = null
    private var myShips = Array(10) { IntArray(10) }; var shipIdToSize = mutableMapOf<Int, Int>()
    private var myShots = Array(10) { IntArray(10) }; var opponentShots = Array(10) { IntArray(10) }
    private var computerShips = Array(10) { IntArray(10) }; var computerShipIdToSize = mutableMapOf<Int, Int>()
    private var opponentSunkShips = mutableListOf<Int>(); var sunkShipsRects = mutableListOf<Rect>()
    private var isNaviPlacing = true; val shipSizes = intArrayOf(4, 3, 3, 2, 2, 2, 1, 1, 1, 1)
    private var currentShipIndex = 0; var isHorizontal = true; var totalSegments = 20
    private var isNaviMyTurn = false; var naviStatusTextView: TextView? = null; var btnRotate: Button? = null

    // Chess
    private var chessView: ChessView? = null; var playerColor: String = "WHITE"
    private var chessBoard = Array(8) { arrayOfNulls<String>(8) }; var currentTurnColor: String = "WHITE"
    private var selectedRow: Int = -1; var selectedCol: Int = -1; var chessCursorRow: Int = 0; var chessCursorCol: Int = 0
    private var chessStatusTextView: TextView? = null; val whiteCaptured = mutableListOf<String>(); val blackCaptured = mutableListOf<String>()
    private var isChessGameOver = false; var serverWasWhiteLastTime = false; var chessDifficulty = 1; private var isChessSameScreen = false
    private val chessMoves = mutableListOf<String>()
    private var chessCursorOnLeft = false
    private var selectionButtonIndex = 0; var isSelectionActive = true; var isChessReplaying = false
    private var whiteKingMoved = false; var whiteRookA1Moved = false; var whiteRookH1Moved = false; var blackKingMoved = false; var blackRookA8Moved = false; var blackRookH8Moved = false; var enPassantSquare: Pair<Int, Int>? = null
    private var isDragging = false; var dragX = 0f; var dragY = 0f; var animatingPiece: String? = null
    private var animStartRow = -1; var animStartCol = -1; var animEndRow = -1; var animEndCol = -1; var animProgress = 1f 
    private var animatingCapturedPiece: String? = null; var animCapturedStartX = 0f; var animCapturedStartY = 0f; var animCapturedTargetX = 0f; var animCapturedTargetY = 0f; var animCapturedProgress = 1f
    private val animDuration = 600L; private val slowAnimDuration = 1500L; var animStartTime = 0L; var capturedAnimStartTime = 0L

    private var isServer = false; var isSinglePlayer = false

    // Permessi runtime (Android 12+): senza BLUETOOTH_CONNECT/SCAN e
    // NEARBY_WIFI_DEVICES (o ACCESS_FINE_LOCATION fino ad Android 12)
    // bondedDevices/listen/connect lanciano SecurityException.
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { !it }) {
            Toast.makeText(this, "Senza i permessi Bluetooth/Wi-Fi la modalita 2 giocatori potrebbe non funzionare", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms += Manifest.permission.BLUETOOTH_CONNECT
            perms += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            perms += Manifest.permission.ACCESS_FINE_LOCATION
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isTV = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        if (!isTV) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        setContentView(R.layout.activity_main)

        mainLayout = findViewById(R.id.gameArea); bottomBar = findViewById(R.id.bottomBar); drawerLayout = findViewById(R.id.drawerLayout)
        menuScroll = findViewById(R.id.menuScroll); menuPanel = findViewById(R.id.menuPanel); btnMainMenu = findViewById(R.id.btnMainMenu); btnMic = findViewById(R.id.btnMic)
        
        if (isTV) mainLayout.setBackgroundColor(Color.BLACK) else mainLayout.setBackgroundColor(Color.WHITE)

        setupNavigationDrawer()
        drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) { 
                if (currentGame == "Scacchi") { chessCursorOnLeft = true; chessView?.invalidate() }
                menuPanel.requestFocus()
            }
            override fun onDrawerClosed(drawerView: View) { 
                if (currentGame == "Scacchi") { 
                    chessCursorOnLeft = false; chessView?.invalidate() 
                    mainLayout.requestFocus()
                } 
            }
        })
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.LEFT)
        showMainMenuButton()

        btnMainMenu.setOnClickListener {
            expandedMenuSection = if (currentGame == "Scacchi") "Scacchi" else "Giochi"
            setupNavigationDrawer()
            drawerLayout.openDrawer(Gravity.LEFT)
        }
        btnMic.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { startVoiceRecording(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { stopAndSendVoiceRecording(); true }
                else -> false
            }
        }
        findViewById<Button>(R.id.btnExit).setOnClickListener { finishAndRemoveTask(); exitProcess(0) }

        mainLayout.post { screenWidth = mainLayout.width; screenHeight = mainLayout.height }
        mainLayout.setOnTouchListener { _, event -> handleTouch(event); true }
        mainLayout.isFocusable = true; mainLayout.isFocusableInTouchMode = true

        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter() ?: null as BluetoothAdapter
        wifiP2pManager = getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
        wifiChannel = wifiP2pManager.initialize(this, mainLooper, null)
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifiManager.createMulticastLock("TwoPhonesDiscovery").apply { setReferenceCounted(true) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerLayout.isDrawerOpen(Gravity.LEFT)) {
                    drawerLayout.closeDrawer(Gravity.LEFT)
                }
            }
        })
        requestNeededPermissions()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (drawerLayout.isDrawerOpen(Gravity.LEFT)) return super.onKeyDown(keyCode, event)
        if (btnMainMenu.hasFocus() && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            return super.onKeyDown(keyCode, event)
        }
        if (currentGame == "Scacchi") {
            if (keyCode == 185) {
                btnMainMenu.requestFocus()
                return true
            }
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (chessCursorRow > 0) chessCursorRow--; chessView?.invalidate(); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (chessCursorRow < 7) chessCursorRow++; chessView?.invalidate(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { 
                    if (chessCursorCol > 0) chessCursorCol--
                    chessView?.invalidate(); return true 
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (chessCursorCol < 7) chessCursorCol++; chessView?.invalidate(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (isChessGameOver || isChessReplaying || (!isChessSameScreen && playerColor != currentTurnColor) || animProgress < 1f) return true
                    val ar = if (playerColor == "BLACK") 7 - chessCursorRow else chessCursorRow
                    val ac = if (playerColor == "BLACK") 7 - chessCursorCol else chessCursorCol
                    if (selectedRow == -1) { 
                        val p = chessBoard[ar][ac]
                        val isMyTurnColor = if (isChessSameScreen) p?.startsWith(if (currentTurnColor == "WHITE") "W" else "B") == true else p?.startsWith(if (playerColor == "WHITE") "W" else "B") == true
                        if (p != null && isMyTurnColor) { selectedRow = ar; selectedCol = ac } 
                    }
                    else { if (isValidChessMove(selectedRow, selectedCol, ar, ac, chessBoard)) { if (!isSinglePlayer && !isChessSameScreen) broadcast("CHESS_MOVE:$selectedRow,$selectedCol,$ar,$ac;"); moveChessPiece(selectedRow, selectedCol, ar, ac, animate = true) }; selectedRow = -1; selectedCol = -1 }
                    chessView?.invalidate(); return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() { super.onPause(); try { unregisterReceiver(wifiReceiver) } catch (e: Exception) {}; try { if (multicastLock?.isHeld == true) multicastLock?.release() } catch (e: Exception) {} }
    override fun onResume() { super.onResume(); registerReceiver(wifiReceiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)); try { multicastLock?.acquire() } catch (e: Exception) {} }
    override fun onDestroy() { super.onDestroy(); synchronized(connectedThreads) { connectedThreads.forEach { it.cancel() } } }

    private fun returnToMainMenu() { 
        runOnUiThread { 
            currentGame = null; isChessSameScreen = false; clearAllGameViews(); setupNavigationDrawer()
            showMainMenuButton()
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.LEFT)
            drawerLayout.closeDrawers()
        } 
    }
    private fun shareChessGame() { val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date()); val cnt = "Partita Scacchi - $ts\n\n" + chessMoves.joinToString("\n"); val intent = Intent().apply { action = Intent.ACTION_SEND; putExtra(Intent.EXTRA_TEXT, cnt); type = "text/plain" }; startActivity(Intent.createChooser(intent, "Condividi...")); returnToMainMenu() }
    private fun saveChessGameToDownloads() {
        val isCheck = isKingInCheck(currentTurnColor, chessBoard)
        val hasMoves = getAllLegalMoves(currentTurnColor, chessBoard).isNotEmpty()
        val isMate = isCheck && !hasMoves
        val isStalemate = !isCheck && !hasMoves
        val isIM = checkInsufficientMaterial()
        val prefix = when {
            isMate -> "Matto"
            isStalemate || isIM -> "Patta"
            else -> "scacchi"
        }
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val name = "${prefix}_$ts.txt"; val cnt = "Partita Scacchi - $ts\n\n" + chessMoves.joinToString("\n"); try { val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS); if (!dir.exists()) dir.mkdirs(); val f = java.io.File(dir, name); f.writeText(cnt); android.media.MediaScannerConnection.scanFile(this, arrayOf(f.absolutePath), null, null); Toast.makeText(this, "Salvata in Download", Toast.LENGTH_SHORT).show() } catch (e: Exception) { try { java.io.File(getExternalFilesDir(null), name).writeText(cnt) } catch (e2: Exception) {} }
    }

    private fun showMainMenuButton() {
        btnMainMenu.visibility = View.VISIBLE
        btnMainMenu.isFocusable = true
        btnMainMenu.isFocusableInTouchMode = true
        btnMainMenu.bringToFront()
        btnMic.visibility = View.VISIBLE
        btnMic.bringToFront()
    }


    private fun startVoiceRecording() {
        if (isRecordingVoice) return
        if (connectedThreads.isEmpty()) {
            Toast.makeText(this, "Nessun giocatore collegato", Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            Toast.makeText(this, "Concedi il permesso microfono e riprova", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val file = java.io.File(cacheDir, "voice_out.m4a")
            @Suppress("DEPRECATION")
            voiceRecorder = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(32000)
                setAudioSamplingRate(22050)
                setMaxDuration(30000)
                setOutputFile(file.absolutePath)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopAndSendVoiceRecording()
                }
                prepare()
                start()
            }
            isRecordingVoice = true
            btnMic.text = "🔴"
            Toast.makeText(this, "Registrazione… rilascia per inviare", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            isRecordingVoice = false
            btnMic.text = "🎤"
            Toast.makeText(this, "Microfono non disponibile", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAndSendVoiceRecording() {
        if (!isRecordingVoice) return
        isRecordingVoice = false
        btnMic.text = "🎤"
        val recorder = voiceRecorder
        voiceRecorder = null
        try {
            recorder?.stop()
        } catch (e: Exception) {
            recorder?.release()
            Toast.makeText(this, "Messaggio troppo breve", Toast.LENGTH_SHORT).show()
            return
        }
        recorder?.release()
        Thread {
            try {
                val bytes = java.io.File(cacheDir, "voice_out.m4a").readBytes()
                if (bytes.isEmpty()) return@Thread
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val chunks = encoded.chunked(900)
                broadcast("VOICE_START:${chunks.size};")
                chunks.forEachIndexed { index, chunk -> broadcast("VOICE_CHUNK:$index:$chunk;") }
                broadcast("VOICE_END;")
                runOnUiThread { Toast.makeText(this, "🎤 Messaggio vocale inviato", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Invio vocale fallito", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun playIncomingVoiceIfComplete() {
        if (!incomingVoiceEnded || incomingVoiceTotal < 0) return
        if (incomingVoiceChunks.size < incomingVoiceTotal) return
        try {
            val encoded = (0 until incomingVoiceTotal).joinToString("") { incomingVoiceChunks[it] ?: "" }
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            val file = java.io.File(cacheDir, "voice_in.m4a")
            file.writeBytes(bytes)
            voicePlayer?.release()
            voicePlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { it.release(); voicePlayer = null }
                prepare()
                start()
            }
            Toast.makeText(this, "🎤 Messaggio vocale", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Messaggio vocale non riproducibile", Toast.LENGTH_SHORT).show()
        }
        incomingVoiceChunks.clear()
        incomingVoiceTotal = -1
        incomingVoiceEnded = false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun roundedBackground(color: String, radiusDp: Int = 14): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.parseColor(color))
        }

    private fun menuRow(label: String, danger: Boolean = false, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 17f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(Color.parseColor(if (danger) "#FCA5A5" else "#F8FAFC"))
            background = roundedBackground("#1E293B")
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { bottomMargin = dp(8) }
            setOnClickListener {
                drawerLayout.closeDrawers()
                action()
            }
        }

    private fun addMenuSection(
        title: String,
        icon: String,
        items: List<Pair<String, () -> Unit>>
    ) {
        val expanded = expandedMenuSection == title
        val header = Button(this).apply {
            text = "$icon  $title        ${if (expanded) "▾" else "▸"}"
            tag = "section-$title"
            isAllCaps = false
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(Color.WHITE)
            background = roundedBackground(if (expanded) "#2563EB" else "#334155")
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
            ).apply { topMargin = dp(12); bottomMargin = dp(8) }
            setOnClickListener {
                expandedMenuSection = if (expanded) "" else title
                setupNavigationDrawer()
                menuPanel.post {
                    menuPanel.findViewWithTag<View>("section-$title")?.requestFocus()
                }
            }
        }
        menuPanel.addView(header)
        if (expanded) {
            items.forEach { (label, action) -> menuPanel.addView(menuRow(label, action = action)) }
        }
    }

    private fun setupNavigationDrawer() {
        showMainMenuButton()
        menuScroll.visibility = View.VISIBLE
        if (expandedMenuSection == null) {
            expandedMenuSection = if (currentGame == "Scacchi") "Scacchi" else "Giochi"
        }
        menuPanel.removeAllViews()

        menuPanel.addView(TextView(this).apply {
            text = "Two Phones"
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        menuPanel.addView(TextView(this).apply {
            text = when (currentGame) {
                "Scacchi" -> "♟  Partita di scacchi"
                "Navi" -> "🚢  Battaglia navale"
                else -> "Menu principale"
            }
            textSize = 15f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(2), 0, dp(8))
        })

        addMenuSection("Collegamento", "🔗", listOf(
            "Bluetooth — 2 giocatori" to {
                isSinglePlayer = false; isWifiMode = false; setupBluetooth(); updateUIForRole()
            },
            "LAN — 2 giocatori" to {
                isSinglePlayer = false; isWifiMode = true; isServer = false
                startWifiServer()
                Toast.makeText(this, "Ricerca dispositivi in rete…", Toast.LENGTH_SHORT).show()
                startLanDiscovery(); updateUIForRole()
            }
        ))

        addMenuSection("Giochi", "🎮", listOf("Navi", "Scacchi").map { name ->
            (if (name == "Navi") "🚢  Navi" else "♟  Scacchi") to {
                if (isSinglePlayer) {
                    when (name) { "Navi" -> startNaviGame(); "Scacchi" -> startChessGame(true) }
                } else broadcast("GAME_REQ:$name;")
            }
        })

        val chessItems = mutableListOf<Pair<String, () -> Unit>>()
        if (currentGame == "Scacchi") {
            chessItems += "↻  Ricomincia partita" to { handleChessButtonClick("RICOMINCIA") }
            chessItems += "📂  Carica partita" to { handleChessButtonClick("CARICA") }
            chessItems += "💾  Salva partita" to { handleChessButtonClick("SALVA") }
            chessItems += "▶  Replay mosse" to { handleChessButtonClick("REPLAY") }
        }
        chessItems += "👤  Giocatore singolo" to {
            isSinglePlayer = true; isServer = true; isChessSameScreen = false; playerColor = "WHITE"
            startChessGame(true); updateUIForRole()
        }
        chessItems += "👥  2 giocatori (stesso schermo)" to {
            isSinglePlayer = false; isServer = true; isChessSameScreen = true; playerColor = "WHITE"
            startChessGame(true); updateUIForRole()
        }
        addMenuSection("Scacchi", "♟", chessItems)

        menuPanel.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
            ).apply { topMargin = dp(16); bottomMargin = dp(12) }
        })
        menuPanel.addView(menuRow("⏻  Esci dall'app", danger = true) {
            finishAndRemoveTask(); exitProcess(0)
        })

        if (currentGame == "Scacchi") chessCursorOnLeft = true
    }

    private fun getGatewayIp(): String { val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager; val ip = wm.dhcpInfo.gateway; return if (ip == 0) "192.168.43.1" else String.format("%d.%d.%d.%d", ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff) }

    private fun updateUIForRole() {
        runOnUiThread {
            setupNavigationDrawer()
            showMainMenuButton()
        }
    }

    private var deviceListDialog: AlertDialog? = null

    @SuppressLint("MissingPermission")
    private fun setupBluetooth() {
        if (isSinglePlayer) return
        val paired = try { bluetoothAdapter.bondedDevices } catch (e: SecurityException) {
            requestNeededPermissions()
            Toast.makeText(this, "Concedi i permessi Bluetooth e riprova", Toast.LENGTH_LONG).show()
            return
        }
        val ns = mutableListOf<String>()
        val ds = mutableListOf<BluetoothDevice>()
        paired?.forEach { ns.add(it.name ?: "Unknown"); ds.add(it) }
        
        runOnUiThread {
            deviceListDialog?.dismiss()
            deviceListDialog = AlertDialog.Builder(this)
                .setTitle("Seleziona Dispositivo Bluetooth")
                .setItems(ns.toTypedArray()) { _, p -> ConnectThread(ds[p]).start() }
                .setNegativeButton("Annulla", null)
                .show()
        }
        serverThread = AcceptThread()
        serverThread?.start()
    }
    private inner class ConnectThread(private val d: BluetoothDevice) : Thread() { @SuppressLint("MissingPermission") override fun run() { val s: BluetoothSocket? = try { d.createRfcommSocketToServiceRecord(MY_UUID) } catch (e: Exception) { null }; try { s?.connect(); s?.let { manageConnectedSocket(it, false) } } catch (e: Exception) { try { s?.close() } catch (e2: Exception) {} } } }
    @SuppressLint("MissingPermission")
    private fun setupWifiP2p() { runOnUiThread { }; wifiP2pManager.discoverPeers(wifiChannel, object : WifiP2pManager.ActionListener { override fun onSuccess() {}; override fun onFailure(r: Int) {} }) }

    private fun localIpAddresses(): Set<String> {
        val result = mutableSetOf<String>()
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs.hasMoreElements()) {
                val i = ifs.nextElement()
                if (i.isLoopback || !i.isUp) continue
                for (ia in i.interfaceAddresses) {
                    ia.address.hostAddress?.let { if (it.contains(".")) result.add(it) }
                }
            }
        } catch (e: Exception) {}
        return result
    }

    private fun startWifiServer() {
        try { wifiServerSocket?.close() } catch (e: Exception) {}
        wifiServerSocket = null
        wifiServerThread?.interrupt()
        wifiServerThread = WifiServerThread()
        wifiServerThread?.start()
    }


    private fun sendUdp(ip: String, payload: String) {
        Thread {
            try {
                val socket = DatagramSocket()
                val bytes = payload.toByteArray()
                socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(ip), 8889))
                socket.close()
            } catch (e: Exception) {}
        }.start()
    }

    private fun sendUdpSync(ip: String, payload: String) {
        try {
            val socket = DatagramSocket()
            val bytes = payload.toByteArray()
            socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(ip), 8889))
            socket.close()
        } catch (e: Exception) {}
    }

    // UDP affidabile: un messaggio alla volta, con numero di sequenza,
    // conferma (ACK) dal ricevitore e ritrasmissione se la conferma non arriva.
    // Senza questo, un datagramma perso = mossa persa o vocale che non parte mai.
    private inner class LanUdpThread(private val peerIp: String) : ThreadInterface {
        private val queue = LinkedBlockingQueue<String>()
        @Volatile private var running = true
        @Volatile private var ackedSeq = -1
        private var nextSeq = 0
        private val sender = Thread {
            while (running) {
                val text = try { queue.take() } catch (e: InterruptedException) { break }
                val seq = ++nextSeq
                var attempts = 0
                while (running && ackedSeq < seq && attempts < 12) {
                    sendUdpSync(peerIp, "MSG:$seq:$text")
                    attempts++
                    var waited = 0
                    while (running && ackedSeq < seq && waited < 400) {
                        try { Thread.sleep(20) } catch (e: InterruptedException) { break }
                        waited += 20
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        fun onAck(seq: Int) { if (seq > ackedSeq) ackedSeq = seq }

        override fun write(b: ByteArray) {
            val text = String(b).trim()
            if (text.isEmpty()) return
            queue.offer(text)
        }
        override fun cancel() { running = false; sender.interrupt() }
    }

    private fun startUdpLanConnection(ip: String, initiator: Boolean) {
        lanPeerIp = ip
        isServer = !initiator
        val thread = LanUdpThread(ip)
        synchronized(connectedThreads) {
            connectedThreads.filterIsInstance<LanUdpThread>().forEach { it.cancel() }
            connectedThreads.removeAll { it is LanUdpThread }
            connectedThreads.add(thread)
        }
        currentLanThread = thread
        if (initiator) {
            val session = (System.currentTimeMillis() % 1000000000).toString()
            lanSessionId = session
            lastLanSeqReceived = -1
            Thread {
                repeat(5) {
                    sendUdp(ip, "HELLO:$session")
                    try { Thread.sleep(600) } catch (e: Exception) {}
                }
            }.start()
        }
        runOnUiThread {
            deviceListDialog?.dismiss()
            Toast.makeText(this, "WiFi OK!", Toast.LENGTH_SHORT).show()
            updateUIForRole()
        }
    }

    private fun startLanDiscovery() {
        discoveredLanDevices.clear(); udpDiscoveryThread?.interrupt(); udpDiscoveryThread = Thread {
            val s = try { DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(8889)) } } catch (e: Exception) { null }
            s?.let { ds ->
                ds.broadcast = true; ds.soTimeout = 3000; val bc = Thread {
                    try { val os = DatagramSocket(); os.broadcast = true; val msg = "DISCOVERY_REQ:${Build.MODEL}".toByteArray()
                        while (!Thread.currentThread().isInterrupted && isWifiMode && currentGame == null && connectedThreads.isEmpty()) {
                            try { os.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), 8889)) } catch(e:Exception){}
                            try {
                                val ifs = NetworkInterface.getNetworkInterfaces()
                                while (ifs.hasMoreElements()) {
                                    val i = ifs.nextElement(); if (i.isLoopback || !i.isUp) continue
                                    for (ia in i.interfaceAddresses) {
                                        val ad = ia.address.hostAddress; if (ad != null && ad.contains(".") && !ad.startsWith("127.")) {
                                            val sn = ad.substringBeforeLast(".")
                                            try { os.send(DatagramPacket(msg, msg.size, InetAddress.getByName("$sn.255"), 8889)) } catch (e: Exception) {}
                                            for (idx in 1..254) { try { os.send(DatagramPacket(msg, msg.size, InetAddress.getByName("$sn.$idx"), 8889)) } catch (e: Exception) {} }
                                        }
                                    }
                                }
                            } catch (e: Exception) {}
                            Thread.sleep(4000)
                        }
                        os.close()
                    } catch (e: Exception) {}
                }; bc.start(); val buf = ByteArray(8192)
                while (!Thread.currentThread().isInterrupted && isWifiMode) {
                    try { val p = DatagramPacket(buf, buf.size); ds.receive(p); val msg = String(p.data, 0, p.length); val ip = p.address.hostAddress ?: ""
                        if (ip in localIpAddresses()) continue
                        if (msg.startsWith("DISCOVERY_REQ:")) { discoveredLanDevices[ip] = msg.substring(14); val res = "DISCOVERY_RES:${Build.MODEL}".toByteArray(); ds.send(DatagramPacket(res, res.size, p.address, 8889)); refreshDeviceList() }
                        else if (msg.startsWith("DISCOVERY_RES:")) { discoveredLanDevices[ip] = msg.substring(14); refreshDeviceList() }
                        else if (msg == "CONNECT_BACK" && connectedThreads.isEmpty()) {
                            startUdpLanConnection(ip, initiator = false)
                        }
                        else if (msg == "HELLO" || msg.startsWith("HELLO:")) {
                            val session = if (msg.startsWith("HELLO:")) msg.substring(6) else "legacy"
                            if (session != lanSessionId) {
                                // Nuova sessione: azzera la sequenza ricevuta,
                                // altrimenti i primi messaggi verrebbero scartati come duplicati.
                                lanSessionId = session
                                lastLanSeqReceived = -1
                                startUdpLanConnection(ip, initiator = false)
                            }
                            sendUdp(ip, "HELLO_ACK")
                        }
                        else if (msg.startsWith("ACK:")) {
                            msg.substring(4).toIntOrNull()?.let { currentLanThread?.onAck(it) }
                        }
                        else if (msg == "HELLO_ACK") {
                            // Collegamento UDP confermato dall'altro telefono.
                        }
                        else if (msg.startsWith("MSG:")) {
                            if (lanPeerIp == null) startUdpLanConnection(ip, initiator = false)
                            val rest = msg.substring(4)
                            val sep = rest.indexOf(':')
                            val seq = if (sep > 0) rest.substring(0, sep).toIntOrNull() else null
                            if (seq != null) {
                                sendUdp(ip, "ACK:$seq")
                                if (seq != lastLanSeqReceived) {
                                    lastLanSeqReceived = seq
                                    rest.substring(sep + 1).split(";").forEach {
                                        if (it.trim().isNotEmpty()) processReceivedMessage(it.trim(), currentLanThread ?: LanUdpThread(ip))
                                    }
                                }
                            } else {
                                rest.split(";").forEach {
                                    if (it.trim().isNotEmpty()) processReceivedMessage(it.trim(), currentLanThread ?: LanUdpThread(ip))
                                }
                            }
                        }
                    } catch (e: Exception) {}
                }; bc.interrupt(); ds.close()
            }
        }; udpDiscoveryThread?.start()
    }

    private var lastDeviceListSignature = ""

    private fun refreshDeviceList() {
        if (!isWifiMode || currentGame != null || connectedThreads.isNotEmpty()) return
        runOnUiThread {
            val entries = synchronized(discoveredLanDevices) {
                discoveredLanDevices.entries.map { it.key to it.value }
            }
            if (entries.isEmpty()) return@runOnUiThread
            val signature = entries.joinToString("|") { "${it.second} (${it.first})" }
            if (signature == lastDeviceListSignature && deviceListDialog?.isShowing == true) return@runOnUiThread
            lastDeviceListSignature = signature
            val labels = entries.map { "${it.second} (${it.first})" } + "Inserisci IP manualmente…"
            deviceListDialog?.dismiss()
            deviceListDialog = AlertDialog.Builder(this)
                .setTitle("Dispositivi in Rete")
                .setItems(labels.toTypedArray()) { _, pos ->
                    if (pos < entries.size) {
                        startUdpLanConnection(entries[pos].first, initiator = true)
                    } else {
                        val input = EditText(this).apply {
                            hint = "Es. 192.168.1.50"
                            inputType = android.text.InputType.TYPE_CLASS_PHONE
                        }
                        AlertDialog.Builder(this)
                            .setTitle("IP dell'altro telefono")
                            .setView(input)
                            .setPositiveButton("Collega") { _, _ ->
                                val ip = input.text.toString().trim()
                                if (ip.isNotEmpty()) startUdpLanConnection(ip, initiator = true)
                            }
                            .setNegativeButton("Annulla", null)
                            .show()
                    }
                }
                .setNegativeButton("Chiudi", null)
                .show()
        }
    }

    private inner class WifiServerThread : Thread() {
        override fun run() {
            var ss: ServerSocket? = null
            try {
                ss = ServerSocket(); ss.reuseAddress = true; ss.bind(InetSocketAddress(8888)); wifiServerSocket = ss
                while (!isInterrupted) { val s = ss.accept(); manageWifiSocket(s, true) }
            } catch (e: IOException) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Server LAN non avviato: ${e.message}", Toast.LENGTH_LONG).show() }
            } finally { try { ss?.close() } catch (e: Exception) {} }
        }
    }
    private inner class WifiConnectThread(val h: String, val allowReverse: Boolean = true) : Thread() {
        override fun run() {
            val s = Socket()
            try {
                s.reuseAddress = true
                s.connect(InetSocketAddress(h, 8888), 5000)
                manageWifiSocket(s, false)
            } catch (e: IOException) {
                try { s.close() } catch (e2: Exception) {}
                if (allowReverse) {
                    // TCP verso l'altro telefono bloccato/in timeout: chiedigli via UDP
                    // di collegarsi lui a noi (il nostro server LAN è in ascolto).
                    try {
                        val udp = DatagramSocket()
                        val msg = "CONNECT_BACK".toByteArray()
                        udp.send(DatagramPacket(msg, msg.size, InetAddress.getByName(h), 8889))
                        udp.close()
                        runOnUiThread { Toast.makeText(this@MainActivity, "Provo collegamento inverso…", Toast.LENGTH_LONG).show() }
                    } catch (e2: Exception) {
                        runOnUiThread { Toast.makeText(this@MainActivity, "Collegamento fallito $h: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                } else {
                    runOnUiThread { Toast.makeText(this@MainActivity, "Collegamento fallito $h: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }
        }
    }

    private fun manageWifiSocket(s: Socket, a: Boolean) {
        isServer = a
        udpDiscoveryThread?.interrupt()
        runOnUiThread {
            deviceListDialog?.dismiss()
            Toast.makeText(this, "WiFi OK!", Toast.LENGTH_SHORT).show()
            updateUIForRole()
        }
        val t = WifiConnectedThread(s)
        connectedThreads.add(t)
        t.start()
    }
    private fun manageConnectedSocket(s: BluetoothSocket, a: Boolean) {
        isServer = a
        runOnUiThread {
            deviceListDialog?.dismiss()
            Toast.makeText(this, "BT OK!", Toast.LENGTH_SHORT).show()
            updateUIForRole()
        }
        val t = ConnectedThread(s)
        connectedThreads.add(t)
        t.start()
    }
    private fun clearAllGameViews() {
        val isTV = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK); if (isTV) mainLayout.setBackgroundColor(Color.BLACK) else mainLayout.setBackgroundColor(Color.WHITE); isChessReplaying = false
        chessView?.let { mainLayout.removeView(it) }; chessView = null; chessStatusTextView?.let { mainLayout.removeView(it) }; chessStatusTextView = null
        naviView?.let { mainLayout.removeView(it) }; naviView = null
        naviStatusTextView?.let { mainLayout.removeView(it) }; naviStatusTextView = null; btnRotate?.let { mainLayout.removeView(it) }; btnRotate = null
        sunkShipsRects.clear()
        if (currentGame == null) {
            bottomBar.visibility = View.GONE
            showMainMenuButton()
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.LEFT)
        }
    }

    private fun handleTouch(event: MotionEvent) {
        if (currentGame != null && bottomBar.visibility == View.VISIBLE) bottomBar.visibility = View.GONE
        if (currentGame == "Scacchi") handleChessTouch(event)
        else if (currentGame == "Navi") handleNaviTouch(event)
    }

    private fun handleChessTouch(event: MotionEvent) {
        if (isChessGameOver || isChessReplaying || (!isChessSameScreen && playerColor != currentTurnColor) || animProgress < 1f) return
        val w = chessView?.width?.toFloat() ?: 0f; val h = chessView?.height?.toFloat() ?: 0f; val bs = if (w < h) w else h; val cs = bs / 8; val ox = (w - bs) / 2; val oy = (h - bs) / 2
        val col = ((event.x - ox) / cs).toInt(); val row = ((event.y - oy) / cs).toInt(); val actualRow = if (playerColor == "BLACK") 7 - row else row; val actualCol = if (playerColor == "BLACK") 7 - col else col
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (col in 0..7 && row in 0..7) {
                    val p = chessBoard[actualRow][actualCol]
                    val isMyTurnColor = if (isChessSameScreen) p?.startsWith(if (currentTurnColor == "WHITE") "W" else "B") == true else p?.startsWith(if (playerColor == "WHITE") "W" else "B") == true
                    if (p != null && isMyTurnColor) {
                        selectedRow = actualRow; selectedCol = actualCol; isDragging = true; dragX = event.x; dragY = event.y
                    } else { selectedRow = -1; selectedCol = -1; isDragging = false }
                } else { selectedRow = -1; selectedCol = -1; isDragging = false }
                chessView?.invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (isDragging) { dragX = event.x; dragY = event.y; chessView?.invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    if (event.action == MotionEvent.ACTION_UP && col in 0..7 && row in 0..7 && (actualRow != selectedRow || actualCol != selectedCol)) {
                        if (isValidChessMove(selectedRow, selectedCol, actualRow, actualCol, chessBoard)) {
                            if (!isChessSameScreen) broadcast("CHESS_MOVE:$selectedRow,$selectedCol,$actualRow,$actualCol;")
                            moveChessPiece(selectedRow, selectedCol, actualRow, actualCol, animate = false)
                        }
                    }
                }
                selectedRow = -1; selectedCol = -1; chessView?.invalidate()
            }
        }
    }

    private fun updateChessStatus() {
        val sv = chessStatusTextView ?: return
        runOnUiThread { try { if (currentGame != "Scacchi") return@runOnUiThread; val isCheck = isKingInCheck(currentTurnColor, chessBoard); val hasMoves = getAllLegalMoves(currentTurnColor, chessBoard).isNotEmpty(); val isMate = isCheck && !hasMoves; val isStalemate = !isCheck && !hasMoves; val isIM = checkInsufficientMaterial(); val isDraw = isStalemate || isIM; if (isMate || isDraw) isChessGameOver = true; sv.text = when { isMate -> "SCACCO MATTO!\n" + if (isChessSameScreen) (if (currentTurnColor == "WHITE") "Vince il Nero!" else "Vince il Bianco!") else (if (currentTurnColor == playerColor) "Hai Perso!" else "Hai Vinto!"); isStalemate -> "STALLO!\nLa partita è PATTA"; isIM -> "PATTA!\nMateriale insufficiente"; isChessSameScreen -> { val turn = if (currentTurnColor == "WHITE") "Tocca al Bianco" else "Tocca al Nero"; if (isCheck) "SCACCO! $turn" else turn }; isCheck -> "SCACCO! " + (if (currentTurnColor == playerColor) "Tocca a te" else if (isSinglePlayer) "Tocca all'IA" else "Tocca all'avversario"); playerColor == currentTurnColor -> "Tocca a te"; else -> if (isSinglePlayer) "Tocca all'IA" else "Tocca all'avversario" }; val lp = sv.layoutParams as? ConstraintLayout.LayoutParams; if (lp != null && screenWidth > 0 && screenHeight > 0) { if (isChessSameScreen) { lp.width = ConstraintLayout.LayoutParams.MATCH_PARENT; lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID; lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID; if (currentTurnColor == "WHITE") { lp.topToTop = -1; lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID; lp.bottomMargin = 40; lp.topMargin = 0; sv.rotation = 0f } else { lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID; lp.bottomToBottom = -1; lp.topMargin = 40; lp.bottomMargin = 0; sv.rotation = 180f } } else if (screenWidth > screenHeight) { val bs = screenHeight.toFloat(); val ox = (screenWidth - bs) / 2; lp.width = if (ox > 0) ox.toInt() else 200; lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID; lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID; lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID; lp.endToEnd = -1; lp.topMargin = 0; lp.bottomMargin = 200; sv.rotation = 0f } else { lp.width = ConstraintLayout.LayoutParams.MATCH_PARENT; lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID; lp.bottomToBottom = -1; lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID; lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID; lp.topMargin = 20; lp.bottomMargin = 0; sv.rotation = 0f }; sv.layoutParams = lp }; val isTV = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK); sv.setTextColor(if (isMate || isCheck || isDraw) Color.RED else if (isTV) Color.WHITE else Color.BLACK); if (isMate || isCheck || isDraw) { sv.textSize = 45f; sv.setTypeface(null, Typeface.BOLD) } else { sv.textSize = 35f; sv.setTypeface(null, Typeface.NORMAL) } } catch (e: Exception) {} }
    }

    private fun checkInsufficientMaterial(): Boolean { val ps = mutableListOf<String>(); for (r in 0..7) for (c in 0..7) chessBoard[r][c]?.let { ps.add(it) }; if (ps.size <= 2) return true; if (ps.size == 3) { val o = ps.find { !it.endsWith("KING") }; if (o?.endsWith("KNIGHT") == true || o?.endsWith("BISHOP") == true) return true }; return false }
    private fun isKingInCheck(color: String, board: Array<Array<String?>>): Boolean { var kr = -1; var kc = -1; val kn = if (color == "WHITE") "W_KING" else "B_KING"; for (r in 0..7) for (c in 0..7) if (board[r][c] == kn) { kr = r; kc = c }; if (kr == -1) return false; val oc = if (color == "WHITE") "BLACK" else "WHITE"; return isSquareUnderAttack(kr, kc, oc, board) }
    private fun isSquareUnderAttack(r: Int, c: Int, ac: String, b: Array<Array<String?>>): Boolean { val ap = if (ac == "WHITE") "W" else "B"; for (row in 0..7) for (col in 0..7) { val p = b[row][col]; if (p != null && p.startsWith(ap)) { if (p.endsWith("PAWN")) { val d = if (p.startsWith("W")) -1 else 1; if (abs(c - col) == 1 && r - row == d) return true } else if (p.endsWith("KING")) { if (abs(r - row) <= 1 && abs(c - col) <= 1) return true } else if (isValidBasicMove(row, col, r, c, b, ignoreCheck = true)) return true } }; return false }
    private fun isValidChessMove(fr: Int, fc: Int, tr: Int, tc: Int, b: Array<Array<String?>>): Boolean { if (!isValidBasicMove(fr, fc, tr, tc, b)) return false; val p = b[fr][fc] ?: return false; val t = b[tr][tc]; val cl = if (p.startsWith("W")) "WHITE" else "BLACK"; var epc: String? = null; var epr = -1; if (p.endsWith("PAWN") && t == null && fc != tc) { epr = if (p.startsWith("W")) 3 else 4; epc = b[epr][tc]; b[epr][tc] = null }; b[tr][tc] = p; b[fr][fc] = null; val ic = isKingInCheck(cl, b); b[fr][fc] = p; b[tr][tc] = t; if (epc != null) b[epr][tc] = epc; return !ic }
    private fun isValidBasicMove(fr: Int, fc: Int, tr: Int, tc: Int, b: Array<Array<String?>>, ignoreCheck: Boolean = false): Boolean { val p = b[fr][fc] ?: return false; val tp = b[tr][tc]; if (tp != null && tp.startsWith(p.take(1))) return false; val dr = tr - fr; val dc = tc - fc; val adr = abs(dr); val adc = abs(dc); return when (p.substring(2)) { "PAWN" -> { val d = if (p.startsWith("W")) -1 else 1; if (dc == 0) { if (dr == d && tp == null) true else if (dr == 2 * d && fr == (if (d == -1) 6 else 1) && tp == null && b[fr + d][fc] == null) true else false } else if (adc == 1 && dr == d) { if (tp != null) true else enPassantSquare?.let { it.first == tr && it.second == tc } ?: false } else false }; "ROOK" -> (dr == 0 || dc == 0) && isPathClear(fr, fc, tr, tc, b); "KNIGHT" -> (adr == 2 && adc == 1) || (adr == 1 && adc == 2); "BISHOP" -> adr == adc && isPathClear(fr, fc, tr, tc, b); "QUEEN" -> (dr == 0 || dc == 0 || adr == adc) && isPathClear(fr, fc, tr, tc, b); "KING" -> { if (adr <= 1 && adc <= 1) true else if (!ignoreCheck && dr == 0 && adc == 2) { val cl = if (p.startsWith("W")) "WHITE" else "BLACK"; val oc = if (cl == "WHITE") "BLACK" else "WHITE"; if (isKingInCheck(cl, b)) return false; if (dc == 2) { val rm = if (cl == "WHITE") whiteRookH1Moved else blackRookH8Moved; val km = if (cl == "WHITE") whiteKingMoved else blackKingMoved; !km && !rm && isPathClear(fr, fc, fr, 7, b) && !isSquareUnderAttack(fr, fc + 1, oc, b) } else { val rm = if (cl == "WHITE") whiteRookA1Moved else blackRookA8Moved; val km = if (cl == "WHITE") whiteKingMoved else blackKingMoved; !km && !rm && isPathClear(fr, fc, fr, 0, b) && !isSquareUnderAttack(fr, fc - 1, oc, b) } } else false }; else -> false } }
    private fun isPathClear(fr: Int, fc: Int, tr: Int, tc: Int, b: Array<Array<String?>>): Boolean { val sr = if (tr > fr) 1 else if (tr < fr) -1 else 0; val sc = if (tc > fc) 1 else if (tc < fc) -1 else 0; var r = fr + sr; var c = fc + sc; while (r != tr || c != tc) { if (b[r][c] != null) return false; r += sr; c += sc }; return true }
    private fun moveChessPiece(fr: Int, fc: Int, tr: Int, tc: Int, animate: Boolean) { val p = chessBoard[fr][fc] ?: return; val t = chessBoard[tr][tc] ?: (if (p.endsWith("PAWN") && Pair(tr, tc) == enPassantSquare) chessBoard[if (p.startsWith("W")) 3 else 4][tc] else null); if (t != null) { animatingCapturedPiece = t; val w = chessView?.width?.toFloat() ?: 0f; val h = chessView?.height?.toFloat() ?: 0f; val bs = if (w < h) w else h; val cs = bs / 8; val ox = (w - bs) / 2; val oy = (h - bs) / 2; val trw = if (p.endsWith("PAWN") && Pair(tr, tc) == enPassantSquare) (if (p.startsWith("W")) 3 else 4) else tr; animCapturedStartX = (if (playerColor == "BLACK") 7 - tc else tc) * cs + ox; animCapturedStartY = (if (playerColor == "BLACK") 7 - trw else trw) * cs + oy; val cl = if (t.startsWith("W")) whiteCaptured else blackCaptured; val csz = cs * 0.6f; if (screenWidth > screenHeight) { val cx = ox + bs + 20f; animCapturedTargetX = cx + (cl.size % 3) * csz; val sty = if (t.startsWith("W")) oy else oy + bs / 2f; animCapturedTargetY = sty + (cl.size / 3) * csz } else { animCapturedTargetX = ox + (cl.size % 8) * csz; animCapturedTargetY = oy + bs + 50f + (if (t.startsWith("W")) 0 else 1) * csz * 2.5f + (cl.size / 8) * csz }; animCapturedProgress = 0f; capturedAnimStartTime = System.currentTimeMillis(); if (p.endsWith("PAWN") && Pair(tr, tc) == enPassantSquare) chessBoard[trw][tc] = null else chessBoard[tr][tc] = null }; if (animate) { animProgress = 0f; animatingPiece = p; animStartRow = fr; animStartCol = fc; animEndRow = tr; animEndCol = tc; animStartTime = System.currentTimeMillis(); chessBoard[fr][fc] = null; val handler = Handler(Looper.getMainLooper()); handler.post(object : Runnable { override fun run() { val now = System.currentTimeMillis(); val el = now - animStartTime; animProgress = (el.toFloat() / animDuration).coerceAtMost(1f); val cp = animatingCapturedPiece; if (cp != null) { val cel = now - capturedAnimStartTime; animCapturedProgress = (cel.toFloat() / slowAnimDuration).coerceAtMost(1f); if (animCapturedProgress >= 1f) { if (cp.startsWith("W")) whiteCaptured.add(cp) else blackCaptured.add(cp); animatingCapturedPiece = null } }; chessView?.invalidate(); if (animProgress < 1f || (animatingCapturedPiece != null && animCapturedProgress < 1f)) handler.postDelayed(this, 16); if (animProgress >= 1f && animatingPiece != null) { finalizeMove(animatingPiece!!, animStartRow, animStartCol, animEndRow, animEndCol); animatingPiece = null } } }) } else { chessBoard[fr][fc] = null; if (t != null) { if (t.startsWith("W")) whiteCaptured.add(t) else blackCaptured.add(t); animatingCapturedPiece = null }; finalizeMove(p, fr, fc, tr, tc); chessView?.invalidate() } }
    private fun finalizeMove(p: String, fr: Int, fc: Int, tr: Int, tc: Int) { if (p.endsWith("KING") && abs(tc - fc) == 2) { val rr = if (p.startsWith("W")) 7 else 0; if (tc == 6) { chessBoard[rr][5] = chessBoard[rr][7]; chessBoard[rr][7] = null } else { chessBoard[rr][3] = chessBoard[rr][0]; chessBoard[rr][0] = null } }; var fp = p; if (p.endsWith("PAWN")) { if ((p.startsWith("W") && tr == 0) || (p.startsWith("B") && tr == 7)) fp = if (p.startsWith("W")) "W_QUEEN" else "B_QUEEN" }; chessBoard[tr][tc] = fp; if (!isChessReplaying) { val mn = "${'a' + fc}${8 - fr} -> ${'a' + tc}${8 - tr} ($p)"; chessMoves.add(mn) }; enPassantSquare = if (fp.endsWith("PAWN") && abs(tr - fr) == 2) Pair((fr + tr) / 2, fc) else null; if (fp == "W_KING") whiteKingMoved = true else if (fp == "B_KING") blackKingMoved = true else if (fp == "W_ROOK") { if (fc == 0) whiteRookA1Moved = true else if (fc == 7) whiteRookH1Moved = true } else if (fp == "B_ROOK") { if (fc == 0) blackRookA8Moved = true else if (fc == 7) blackRookH8Moved = true }; currentTurnColor = if (currentTurnColor == "WHITE") "BLACK" else "WHITE"; updateChessStatus(); chessView?.invalidate(); if (isSinglePlayer && currentTurnColor != playerColor && !isChessGameOver && !isChessReplaying) makeAiMove() }
    private fun getBestMoveMinimax(d: Int, aiColor: String): Pair<Pair<Int, Int>, Pair<Int, Int>> { val bc = deepCopyBoard(chessBoard); val ms = getAllLegalMoves(aiColor, bc).shuffled(); var bm: Pair<Pair<Int, Int>, Pair<Int, Int>>? = null; var bv = Double.NEGATIVE_INFINITY; val isAiWhite = aiColor == "WHITE"; for (m in ms) { val fp = bc[m.first.first][m.first.second]; val tp = bc[m.second.first][m.second.second]; bc[m.second.first][m.second.second] = fp; bc[m.first.first][m.first.second] = null; val v = minimax(d - 1, bc, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, false, isAiWhite); bc[m.first.first][m.first.second] = fp; bc[m.second.first][m.second.second] = tp; if (v > bv) { bv = v; bm = m } }; return bm ?: ms.random() }
    private fun minimax(d: Int, b: Array<Array<String?>>, al: Double, be: Double, mx: Boolean, aiIsWhite: Boolean): Double { if (d == 0) { val ev = evaluateBoard(b); return if (aiIsWhite) ev else -ev }; var cal = al; var cbe = be; val turnColor = if (mx == aiIsWhite) "WHITE" else "BLACK"; if (mx) { var bv = Double.NEGATIVE_INFINITY; for (m in getAllLegalMoves(if (aiIsWhite) "WHITE" else "BLACK", b)) { val fp = b[m.first.first][m.first.second]; val tp = b[m.second.first][m.second.second]; b[m.second.first][m.second.second] = fp; b[m.first.first][m.first.second] = null; val v = minimax(d - 1, b, cal, cbe, false, aiIsWhite); b[m.first.first][m.first.second] = fp; b[m.second.first][m.second.second] = tp; bv = maxOf(bv, v); cal = maxOf(cal, bv); if (cbe <= cal) break }; return bv } else { var bv = Double.POSITIVE_INFINITY; for (m in getAllLegalMoves(if (aiIsWhite) "BLACK" else "WHITE", b)) { val fp = b[m.first.first][m.first.second]; val tp = b[m.second.first][m.second.second]; b[m.second.first][m.second.second] = fp; b[m.first.first][m.first.second] = null; val v = minimax(d - 1, b, cal, cbe, true, aiIsWhite); b[m.first.first][m.first.second] = fp; b[m.second.first][m.second.second] = tp; bv = minOf(bv, v); cbe = minOf(cbe, bv); if (cbe <= cal) break }; return bv } }
    private fun evaluateBoard(b: Array<Array<String?>>): Double { var t = 0.0; val pP = arrayOf(intArrayOf(0,0,0,0,0,0,0,0), intArrayOf(50,50,50,50,50,50,50,50), intArrayOf(10,10,20,30,30,20,10,10), intArrayOf(5,5,10,25,25,10,5,5), intArrayOf(0,0,0,20,20,0,0,0), intArrayOf(5,-5,-10,0,0,-10,-5,5), intArrayOf(5,10,10,-20,-20,10,10,5), intArrayOf(0,0,0,0,0,0,0,0)); val nP = arrayOf(intArrayOf(-50,-40,-30,-30,-30,-30,-40,-50), intArrayOf(-40,-20,0,0,0,0,-20,-40), intArrayOf(-30,0,10,15,15,10,0,-30), intArrayOf(-30,5,15,20,20,15,5,-30), intArrayOf(-30,0,15,20,20,15,0,-30), intArrayOf(-30,5,10,15,15,10,5,-30), intArrayOf(-40,-20,0,5,5,0,-20,-40), intArrayOf(-50,-40,-30,-30,-30,-30,-40,-50)); for (r in 0..7) for (c in 0..7) { val p = b[r][c] ?: continue; val ty = p.substring(2); val iw = p.startsWith("W"); var v = when (ty) { "PAWN" -> 100.0 + (if (iw) pP[r][c] else pP[7-r][c]); "KNIGHT" -> 320.0 + (if (iw) nP[r][c] else nP[7-r][c]); "BISHOP" -> 330.0; "ROOK" -> 500.0; "QUEEN" -> 900.0; "KING" -> 20000.0; else -> 0.0 }; if (iw) t += v else t -= v }; return t }
    private fun getAllLegalMoves(c: String, b: Array<Array<String?>>): List<Pair<Pair<Int, Int>, Pair<Int, Int>>> { val lm = mutableListOf<Pair<Pair<Int, Int>, Pair<Int, Int>>>(); for (row in 0..7) for (col in 0..7) { val p = b[row][col]; if (p != null && p.startsWith(if (c == "WHITE") "W" else "B")) { for (tr in 0..7) for (tc in 0..7) if (isValidChessMove(row, col, tr, tc, b)) lm.add(Pair(Pair(row, col), Pair(tr, tc))) } }; return lm }
    private fun makeAiMove() { Thread { val aiColor = if (playerColor == "WHITE") "BLACK" else "WHITE"; val bs = deepCopyBoard(chessBoard); val ms = getAllLegalMoves(aiColor, bs); if (ms.isEmpty()) return@Thread; val fm = when (chessDifficulty) { 0 -> ms.random(); 3 -> getBestMoveMinimax(1, aiColor); 4 -> getBestMoveMinimax(2, aiColor); 5 -> getBestMoveMinimax(3, aiColor); 6 -> getBestMoveMinimax(4, aiColor); 7 -> getBestMoveMinimax(5, aiColor); else -> { val sm = ms.map { m -> val f = m.first; val t = m.second; var s = 0; val tg = bs[t.first][t.second]; if (tg != null) s += when (tg.substring(2)) { "PAWN" -> 10; "KNIGHT" -> 30; "BISHOP" -> 30; "ROOK" -> 50; "QUEEN" -> 90; "KING" -> 900; else -> 0 }; if (chessDifficulty == 2) { s += t.first; val tp = bs[f.first][f.second]; val ot = bs[t.first][t.second]; bs[t.first][t.second] = tp; bs[f.first][f.second] = null; if (isKingInCheck(if (aiColor == "WHITE") "BLACK" else "WHITE", bs)) s += 15; bs[f.first][f.second] = tp; bs[t.first][t.second] = ot }; m to s }; val maxS = sm.maxOf { it.second }; sm.filter { it.second == maxS }.map { it.first }.random() } }; runOnUiThread { Handler(Looper.getMainLooper()).postDelayed({ if (currentGame == "Scacchi" && isSinglePlayer && currentTurnColor == aiColor) moveChessPiece(fm.first.first, fm.first.second, fm.second.first, fm.second.second, animate = true) }, 500) } }.start() }

    private fun handleNaviAiMove() { if (currentGame != "Navi" || !isSinglePlayer) return; var r: Int; var c: Int; do { r = (0..9).random(); c = (0..9).random() } while (opponentShots[r][c] != 0); val shipId = computerShips[r][c]; val hit = shipId > 0; opponentShots[r][c] = if (hit) 1 else 2; isNaviMyTurn = true; updateNaviStatus(); naviView?.invalidate(); if (hit && checkNaviGameOver(computerShips, opponentShots)) showGameOverNavi(false) }
    private fun startNaviGame() { runOnUiThread { currentGame = "Navi"; clearAllGameViews(); myShips = Array(10) { IntArray(10) }; shipIdToSize.clear(); myShots = Array(10) { IntArray(10) }; opponentShots = Array(10) { IntArray(10) }; computerShips = Array(10) { IntArray(10) }; computerShipIdToSize.clear(); opponentSunkShips.clear(); sunkShipsRects.clear(); isNaviPlacing = true; currentShipIndex = 0; isHorizontal = true; isNaviMyTurn = isServer; if (isSinglePlayer) placeComputerShips(); mainLayout.post { naviStatusTextView = TextView(this@MainActivity).apply { setTextColor(Color.BLACK); textSize = 20f; gravity = Gravity.CENTER; val lp = ConstraintLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID; lp.topMargin = 10; layoutParams = lp; setPadding(20, 10, 20, 10) }; mainLayout.addView(naviStatusTextView); btnRotate = Button(this@MainActivity).apply { text = "Ruota: Orizzontale"; setOnClickListener { isHorizontal = !isHorizontal; text = if (isHorizontal) "Ruota: Orizzontale" else "Ruota: Verticale" }; val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); layoutParams = lp; x = (screenWidth / 2f) - 150f; y = 120f }; mainLayout.addView(btnRotate); updateNaviStatus(); naviView = NaviView(this@MainActivity).apply { layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }; mainLayout.addView(naviView); bottomBar.visibility = View.GONE; setupNavigationDrawer(); showMainMenuButton() } } }
    private fun startChessReplay() { if (chessMoves.isEmpty() || isChessReplaying) return; isChessReplaying = true; val mt = chessMoves.toList(); initChessBoard(); whiteCaptured.clear(); blackCaptured.clear(); currentTurnColor = "WHITE"; whiteKingMoved = false; whiteRookA1Moved = false; whiteRookH1Moved = false; blackKingMoved = false; blackRookA8Moved = false; blackRookH8Moved = false; enPassantSquare = null; isChessGameOver = false; chessView?.invalidate(); val h = Handler(Looper.getMainLooper()); var i = 0; val r = object : Runnable { override fun run() { if (i < mt.size && currentGame == "Scacchi") { val l = mt[i]; if (l.contains(" -> ")) { val p = l.split(" -> ", " ("); if (p.size >= 2) { val fs = p[0].trim(); val ts = p[1].trim(); moveChessPiece(8 - (fs[1] - '0'), fs[0] - 'a', 8 - (ts[1] - '0'), ts[0] - 'a', animate = true) } }; i++; h.postDelayed(this, animDuration + 400L) } else { isChessReplaying = false } } }; h.postDelayed(r, 500) }
    private fun showLoadGameDialog() { val fs = mutableListOf<java.io.File>(); val ns = mutableListOf<String>(); listOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), getExternalFilesDir(null)).forEach { d -> d?.listFiles { _, n -> (n.startsWith("scacchi_") || n.startsWith("Matto_") || n.startsWith("Patta_")) && n.endsWith(".txt") }?.forEach { fs.add(it); ns.add(it.name) } }; if (fs.isEmpty()) return; AlertDialog.Builder(this).setTitle("Carica").setItems(ns.toTypedArray()) { _, w -> loadChessGameFromFile(fs[w]) }.show() }
    private fun loadChessGameFromFile(f: java.io.File) {
        try {
            val lines = f.readLines()
            initChessBoard()
            chessMoves.clear()
            whiteCaptured.clear()
            blackCaptured.clear()
            currentTurnColor = "WHITE"
            whiteKingMoved = false; whiteRookA1Moved = false; whiteRookH1Moved = false
            blackKingMoved = false; blackRookA8Moved = false; blackRookH8Moved = false
            enPassantSquare = null
            isChessGameOver = false
            broadcast("CHESS_RESET;")
            isChessReplaying = true
            lines.forEach { l ->
                if (l.contains(" -> ")) {
                    val p = l.split(" -> ", " (")
                    if (p.size >= 2) {
                        val fs = p[0].trim()
                        val ts = p[1].trim()
                        val fc = fs[0] - 'a'
                        val fr = 8 - (fs[1] - '0')
                        val tc = ts[0] - 'a'
                        val tr = 8 - (ts[1] - '0')
                        if (fr in 0..7 && fc in 0..7 && tr in 0..7 && tc in 0..7) {
                            moveChessPiece(fr, fc, tr, tc, animate = false)
                            chessMoves.add(l)
                            broadcast("CHESS_LOAD_MOVE:$fr,$fc,$tr,$tc;")
                        }
                    }
                }
            }
            isChessReplaying = false
            chessView?.invalidate()
            updateChessStatus()
        } catch (e: Exception) {
            isChessReplaying = false
        }
    }
    private fun handleChessButtonClick(n: String) {
        when (n) {
            "BACK" -> returnToMainMenu()
            "ESCI" -> {
                if (chessMoves.isNotEmpty()) {
                    AlertDialog.Builder(this).setTitle("Esci").setMessage("Salvare?")
                        .setPositiveButton("Sì") { _, _ -> saveChessGameToDownloads(); returnToMainMenu() }
                        .setNegativeButton("No") { _, _ -> returnToMainMenu() }
                        .setNeutralButton("Annulla", null).show()
                } else returnToMainMenu()
            }
            "CARICA" -> showLoadGameDialog()
            "SALVA" -> {
                saveChessGameToDownloads()
            }
            "RICOMINCIA" -> {
                if (isSinglePlayer || isChessSameScreen) startChessGame(true)
                else {
                    broadcast("START_GAME:Scacchi;")
                    startChessGame(true)
                }
            }
            "REPLAY" -> startChessReplay()
        }
    }
    private fun handleNaviTouch(event: MotionEvent) { if (event.action != MotionEvent.ACTION_UP) return; val w = naviView?.width?.toFloat() ?: 0f; val h = naviView?.height?.toFloat() ?: 0f; val bs = (if (w < h) w else h) * 0.85f; val cs = bs / 10; val ox = (w - bs) / 2; val oy = (h - bs) / 2 + 100f; val col = ((event.x - ox) / cs).toInt(); val row = ((event.y - oy) / cs).toInt(); if (row in 0..9 && col in 0..9) { if (isNaviPlacing) { if (currentShipIndex < shipSizes.size) { val sz = shipSizes[currentShipIndex]; if (canPlaceShip(row, col, sz, isHorizontal, myShips)) { placeShip(row, col, sz, isHorizontal, myShips, shipIdToSize, currentShipIndex); currentShipIndex++; if (currentShipIndex >= shipSizes.size) { isNaviPlacing = false; if (isSinglePlayer && !isNaviMyTurn) Handler(Looper.getMainLooper()).postDelayed({ handleNaviAiMove() }, 1000) }; updateNaviStatus(); naviView?.invalidate() } } } else if (isNaviMyTurn) { if (myShots[row][col] == 0) { if (isSinglePlayer) { val sid = computerShips[row][col]; val hit = sid > 0; myShots[row][col] = if (hit) 1 else 2; if (hit && isShipSunk(sid, computerShips, myShots)) { opponentSunkShips.add(computerShipIdToSize[sid] ?: 0); getShipRect(sid, computerShips)?.let { sunkShipsRects.add(it) } }; isNaviMyTurn = false; updateNaviStatus(); naviView?.invalidate(); if (hit && checkNaviGameOver(computerShips, myShots)) showGameOverNavi(true) else Handler(Looper.getMainLooper()).postDelayed({ handleNaviAiMove() }, 1000) } else broadcast("NAVI_ATTACK:$row,$col;") } } } }
    private inner class NaviView(context: Context) : View(context) { private val p = Paint().apply { isAntiAlias = true; style = Paint.Style.FILL }; override fun onDraw(canvas: Canvas) { if (currentGame != "Navi") return; val w = width.toFloat(); val h = height.toFloat(); val bs = (if (w < h) w else h) * 0.85f; val cs = bs / 10; val ox = (w - bs) / 2; val oy = (h - bs) / 2 + 100f; var fcy = oy - 250f; val rs = opponentSunkShips.toMutableList(); p.color = Color.BLACK; p.textSize = 30f; canvas.drawText("FLOTTA NEMICA:", ox, fcy - 20f, p); listOf(4,3,2,1).zip(listOf(1,2,3,4)).forEach { (s,c) -> for (j in 0 until c) { val sk = rs.remove(s); p.color = if (sk) Color.RED else Color.GRAY; val sx = ox + j*(s*cs*0.35f+20f); for (i in 0 until s) canvas.drawRect(sx+i*cs*0.35f, fcy, sx+(i+1)*cs*0.35f-2, fcy+cs*0.35f, p) }; fcy += cs*0.35f+8f }; p.color = Color.LTGRAY; canvas.drawRect(ox, oy, ox+bs, oy+bs, p); p.style = Paint.Style.FILL; p.color = Color.argb(120, 255, 0, 0); for (r in sunkShipsRects) canvas.drawRect(ox+r.left*cs+4, oy+r.top*cs+4, ox+(r.right+1)*cs-4, oy+(r.bottom+1)*cs-4, p); p.color = Color.BLACK; p.style = Paint.Style.STROKE; for (i in 0..10) { canvas.drawLine(ox+i*cs, oy, ox+i*cs, oy+bs, p); canvas.drawLine(ox, oy+i*cs, ox+bs, oy+i*cs, p) }; p.style = Paint.Style.FILL; for (r in 0..9) for (c in 0..9) { if (isNaviPlacing && myShips[r][c] > 0) { p.color = Color.GREEN; canvas.drawRect(ox+c*cs+2, oy+r*cs+2, ox+(c+1)*cs-2, oy+(r+1)*cs-2, p) } else if (myShots[r][c] == 1) { p.color = Color.RED; canvas.drawCircle(ox+c*cs+cs/2, oy+r*cs+cs/2, cs/3, p) } else if (myShots[r][c] == 2) { p.color = Color.WHITE; canvas.drawCircle(ox+c*cs+cs/2, oy+r*cs+cs/2, cs/3, p) } }; val mz = bs*0.35f; val mc = mz/10; val mx = ox; val my = oy+bs+40f; p.color = Color.DKGRAY; canvas.drawRect(mx, my, mx+mz, my+mz, p); for (r in 0..9) for (c in 0..9) if (myShips[r][c] > 0) { p.color = if (opponentShots[r][c] == 1) Color.RED else Color.GREEN; canvas.drawRect(mx+c*mc+2, my+r*mc+2, mx+(c+1)*mc-2, my+(r+1)*mc-2, p) } else if (opponentShots[r][c] == 2) { p.color = Color.WHITE; canvas.drawCircle(mx+c*mc+mc/2, my+r*mc+mc/2, mc/3, p) } } }
    inner class ChessView(context: Context) : View(context) { private val p = Paint().apply { textAlign = Paint.Align.CENTER; isAntiAlias = true; isFakeBoldText = true }; override fun onDraw(canvas: Canvas) { if (currentGame != "Scacchi") return; val w = width.toFloat(); val h = height.toFloat(); val bs = if (w < h) w else h; val cs = bs / 8; val ox = (w - bs) / 2; val oy = (h - bs) / 2; for (r in 0 until 8) for (c in 0 until 8) { val ar = if (playerColor == "BLACK") 7 - r else r; val ac = if (playerColor == "BLACK") 7 - c else c; p.color = if ((r + c) % 2 == 0) Color.WHITE else Color.parseColor("#444444"); if (ar == selectedRow && ac == selectedCol) p.color = Color.YELLOW; canvas.drawRect(ox + c * cs, oy + r * cs, ox + (c + 1) * cs, oy + (r + 1) * cs, p); if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) && !chessCursorOnLeft && r == chessCursorRow && c == chessCursorCol) { val os = p.style; p.style = Paint.Style.STROKE; p.strokeWidth = 8f; p.color = Color.CYAN; canvas.drawRect(ox + c * cs + 4, oy + r * cs + 4, ox + (c + 1) * cs - 4, oy + (r + 1) * cs - 4, p); p.style = os } }; for (r in 0 until 8) for (c in 0 until 8) { val ar = if (playerColor == "BLACK") 7 - r else r; val ac = if (playerColor == "BLACK") 7 - c else c; if (isDragging && ar == selectedRow && ac == selectedCol) continue; chessBoard[ar][ac]?.let { drawPiece(canvas, it, ox + c * cs, oy + r * cs, cs) } }; if (isDragging && selectedRow in 0..7 && selectedCol in 0..7) chessBoard[selectedRow][selectedCol]?.let { drawPiece(canvas, it, dragX - cs / 2, dragY - cs / 2, cs) }; if (animProgress < 1f && animatingPiece != null) { val sc = if (playerColor == "BLACK") 7 - animStartCol else animStartCol; val sr = if (playerColor == "BLACK") 7 - animStartRow else animStartRow; val ec = if (playerColor == "BLACK") 7 - animEndCol else animEndCol; val er = if (playerColor == "BLACK") 7 - animEndRow else animEndRow; drawPiece(canvas, animatingPiece!!, (sc + (ec - sc) * animProgress) * cs + ox, (sr + (er - sr) * animProgress) * cs + oy, cs) }; if (animCapturedProgress < 1f && animatingCapturedPiece != null) drawPiece(canvas, animatingCapturedPiece!!, animCapturedStartX + (animCapturedTargetX - animCapturedStartX) * animCapturedProgress, animCapturedStartY + (animCapturedTargetY - animCapturedStartY) * animCapturedProgress, cs); if (w > h) { val cx = ox + bs + 20f; val csz = cs * 0.6f; whiteCaptured.forEachIndexed { i, pc -> drawPiece(canvas, pc, cx + (i % 3) * csz, oy + (i / 3) * csz, csz) }; val bsy = oy + bs / 2f; blackCaptured.forEachIndexed { i, pc -> drawPiece(canvas, pc, cx + (i % 3) * csz, bsy + (i / 3) * csz, csz) } } else { val cy = oy + bs + 50f; val csz = cs * 0.6f; whiteCaptured.forEachIndexed { i, pc -> drawPiece(canvas, pc, ox + (i % 8) * csz, cy + (i / 8) * csz, csz) }; val bsy = cy + csz * 2.5f; blackCaptured.forEachIndexed { i, pc -> drawPiece(canvas, pc, ox + (i % 8) * csz, bsy + (i / 8) * csz, csz) } } }
        private fun drawPiece(canvas: Canvas, pc: String, x: Float, y: Float, sz: Float) {
            val bitmap = ChessPieces.bitmap(pc) ?: return
            val height = sz * 0.94f
            val width = height * bitmap.width / bitmap.height
            val left = x + (sz - width) / 2f
            val top = y + sz - height - sz * 0.02f
            p.style = Paint.Style.FILL
            p.isFilterBitmap = true
            canvas.drawBitmap(bitmap, null, RectF(left, top, left + width, top + height), p)
        }
    }

    private fun processReceivedMessage(rawMsg: String, fromThread: ThreadInterface) {
        val msg = rawMsg.trim(); if (msg.isEmpty()) return; runOnUiThread { try {
            when {
                msg.startsWith("START_GAME:") -> { val g = msg.substring(11); when (g) { "Navi" -> startNaviGame(); "Scacchi" -> startChessGame(false) } }
                msg.startsWith("NAVI_ATTACK:") -> { val c = msg.substring(12).split(","); val r = c[0].toInt(); val co = c[1].toInt(); val sid = myShips[r][co]; val hit = sid > 0; opponentShots[r][co] = if (hit) 1 else 2; var ssz = 0; var rs = ""; if (hit && isShipSunk(sid, myShips, opponentShots)) { ssz = shipIdToSize[sid] ?: 0; getShipRect(sid, myShips)?.let { rs = ",${it.left},${it.top},${it.right},${it.bottom}" } }; broadcast("NAVI_RESULT:$r,$co,${if (hit) 1 else 2},$ssz$rs;"); isNaviMyTurn = true; updateNaviStatus(); naviView?.invalidate(); if (hit && checkNaviGameOver(myShips, opponentShots)) { broadcast("NAVI_WIN;"); showGameOverNavi(false) } }
                msg.startsWith("NAVI_RESULT:") -> { val c = msg.substring(12).split(","); val r = c[0].toInt(); val co = c[1].toInt(); val res = c[2].toInt(); val ssz = if (c.size > 3) c[3].toInt() else 0; myShots[r][co] = res; if (ssz > 0) { opponentSunkShips.add(ssz); if (c.size > 7) sunkShipsRects.add(Rect(c[4].toInt(), c[5].toInt(), c[6].toInt(), c[7].toInt())) }; isNaviMyTurn = false; updateNaviStatus(); naviView?.invalidate() }
                msg == "NAVI_WIN" -> showGameOverNavi(true)
                msg == "CHESS_RESET" -> { initChessBoard(); chessMoves.clear(); whiteCaptured.clear(); blackCaptured.clear(); currentTurnColor = "WHITE"; whiteKingMoved = false; whiteRookA1Moved = false; whiteRookH1Moved = false; blackKingMoved = false; blackRookA8Moved = false; blackRookH8Moved = false; enPassantSquare = null; isChessGameOver = false; chessView?.invalidate(); updateChessStatus() }
                msg.startsWith("CHESS_LOAD_MOVE:") -> { val c = msg.substring(16).split(","); moveChessPiece(c[0].toInt(), c[1].toInt(), c[2].toInt(), c[3].toInt(), animate = false) }
                msg.startsWith("CHESS_COLOR:") -> { playerColor = msg.substring(12); updateChessStatus(); chessView?.invalidate() }
                msg.startsWith("CHESS_MOVE:") -> { val c = msg.substring(11).split(","); moveChessPiece(c[0].toInt(), c[1].toInt(), c[2].toInt(), c[3].toInt(), animate = true) }
                msg.startsWith("GAME_REQ:") -> showGameRequestDialog(msg.substring(9))
                msg.startsWith("VOICE_START:") -> {
                    incomingVoiceChunks.clear()
                    incomingVoiceTotal = msg.substring(12).toIntOrNull() ?: -1
                    incomingVoiceEnded = false
                }
                msg.startsWith("VOICE_CHUNK:") -> {
                    val rest = msg.substring(12)
                    val sep = rest.indexOf(':')
                    if (sep > 0) {
                        rest.substring(0, sep).toIntOrNull()?.let { incomingVoiceChunks[it] = rest.substring(sep + 1) }
                    }
                    playIncomingVoiceIfComplete()
                }
                msg == "VOICE_END" -> {
                    incomingVoiceEnded = true
                    playIncomingVoiceIfComplete()
                }
            }
        } catch (e: Exception) {} } }

    private fun broadcast(msg: String) {
        synchronized(connectedThreads) {
            val it = connectedThreads.iterator()
            while (it.hasNext()) {
                val t = it.next()
                try { t.write(msg.toByteArray()) } catch (e: Exception) { it.remove() }
            }
        }
    }

    private fun startChessGame(isInitiator: Boolean = true) {
        runOnUiThread {
            if (isSinglePlayer) {
                val levels = arrayOf("Facile", "Medio", "Difficile", "Avanzato 1", "Avanzato 2", "Esperto 1", "Esperto 2", "Esperto 3")
                AlertDialog.Builder(this).setTitle("Livello Difficoltà")
                    .setItems(levels) { _, which ->
                        chessDifficulty = which
                        playerColor = if (java.util.Random().nextBoolean()) "WHITE" else "BLACK"
                        proceedWithStartChessGame()
                    }.show()
            } else {
                if (isInitiator && !isChessSameScreen) {
                    if (java.util.Random().nextBoolean()) {
                        playerColor = "WHITE"
                        serverWasWhiteLastTime = true
                        broadcast("CHESS_COLOR:BLACK;")
                    } else {
                        playerColor = "BLACK"
                        serverWasWhiteLastTime = false
                        broadcast("CHESS_COLOR:WHITE;")
                    }
                } else if (isChessSameScreen) {
                    playerColor = "WHITE"
                }
                proceedWithStartChessGame()
            }
        }
    }

    private fun proceedWithStartChessGame() {
        runOnUiThread {
            currentGame = "Scacchi"; clearAllGameViews()
            initChessBoard(); whiteCaptured.clear(); blackCaptured.clear()
            currentTurnColor = "WHITE"; isChessGameOver = false; chessMoves.clear()
            mainLayout.post {
                setupNavigationDrawer(); updateChessStatus()
                val isTV = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                chessCursorRow = 7; chessCursorCol = 4; chessCursorOnLeft = false
                showMainMenuButton()
                mainLayout.isFocusable = true; mainLayout.isFocusableInTouchMode = true
                mainLayout.requestFocus()
                chessView = ChessView(this@MainActivity).apply { layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
                mainLayout.addView(chessView); chessStatusTextView = TextView(this@MainActivity).apply { textSize = 20f; gravity = Gravity.CENTER; layoutParams = ConstraintLayout.LayoutParams(ConstraintLayout.LayoutParams.MATCH_PARENT, ConstraintLayout.LayoutParams.WRAP_CONTENT) }
                mainLayout.addView(chessStatusTextView); bottomBar.visibility = View.GONE
                showMainMenuButton()
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.LEFT)
                drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, Gravity.RIGHT)
                if (isSinglePlayer && playerColor == "BLACK") makeAiMove()
            }
        }
    }

    private fun initChessBoard() {
        chessBoard = Array(8) { arrayOfNulls<String>(8) }
        enPassantSquare = null; whiteKingMoved = false; whiteRookA1Moved = false; whiteRookH1Moved = false; blackKingMoved = false; blackRookA8Moved = false; blackRookH8Moved = false
        for (i in 0..7) { chessBoard[1][i] = "B_PAWN"; chessBoard[6][i] = "W_PAWN" }
        val r = arrayOf("ROOK", "KNIGHT", "BISHOP", "QUEEN", "KING", "BISHOP", "KNIGHT", "ROOK")
        for (i in 0..7) { chessBoard[0][i] = "B_${r[i]}"; chessBoard[7][i] = "W_${r[i]}" }
    }

    private fun deepCopyBoard(original: Array<Array<String?>>): Array<Array<String?>> = Array(8) { r -> original[r].copyOf() }

    private inner class ConnectedThread(private val socket: BluetoothSocket) : Thread(), ThreadInterface {
        private val mmInStream = socket.inputStream; private val mmOutStream = socket.outputStream
        override fun run() {
            val reader = mmInStream.bufferedReader()
            while (true) {
                try {
                    val line = reader.readLine() ?: break
                    line.split(";").forEach { if (it.trim().isNotEmpty()) processReceivedMessage(it.trim(), this) }
                } catch (e: IOException) { break }
            }
        }
        override fun write(b: ByteArray) {
            Thread {
                try {
                    synchronized(mmOutStream) {
                        mmOutStream.write(b)
                        if (b.isNotEmpty() && b.last().toInt().toChar() != '\n') mmOutStream.write("\n".toByteArray())
                        mmOutStream.flush()
                    }
                } catch (e: IOException) {}
            }.start()
        }
        override fun cancel() { try { socket.close() } catch (e: IOException) {} }
    }

    private inner class WifiConnectedThread(private val socket: Socket) : Thread(), ThreadInterface {
        private val mmInStream = socket.getInputStream(); private val mmOutStream = socket.getOutputStream()
        override fun run() {
            val reader = mmInStream.bufferedReader()
            while (true) {
                try {
                    val line = reader.readLine() ?: break
                    line.split(";").forEach { if (it.trim().isNotEmpty()) processReceivedMessage(it.trim(), this) }
                } catch (e: IOException) { break }
            }
        }
        override fun write(b: ByteArray) {
            Thread {
                try {
                    synchronized(mmOutStream) {
                        mmOutStream.write(b)
                        if (b.isNotEmpty() && b.last().toInt().toChar() != '\n') mmOutStream.write("\n".toByteArray())
                        mmOutStream.flush()
                    }
                } catch (e: IOException) {}
            }.start()
        }
        override fun cancel() { try { socket.close() } catch (e: IOException) {} }
    }

    @SuppressLint("MissingPermission")
    private inner class AcceptThread : Thread() {
        private val mmServerSocket: BluetoothServerSocket? by lazy(LazyThreadSafetyMode.NONE) {
            bluetoothAdapter.listenUsingRfcommWithServiceRecord(NAME, MY_UUID)
        }
        override fun run() {
            var shouldLoop = true
            while (shouldLoop) {
                val socket: BluetoothSocket? = try { mmServerSocket?.accept() } catch (e: IOException) { shouldLoop = false; null } catch (e: SecurityException) { shouldLoop = false; null }
                socket?.let { manageConnectedSocket(it, true); mmServerSocket?.close(); shouldLoop = false }
            }
        }
        fun cancel() { try { mmServerSocket?.close() } catch (e: IOException) {} }
    }

    private fun showGameRequestDialog(game: String) { runOnUiThread { AlertDialog.Builder(this).setTitle("Richiesta Gioco").setMessage("Vuoi giocare a $game?").setPositiveButton("Sì") { _, _ -> broadcast("START_GAME:$game;"); when (game) { "Navi" -> startNaviGame(); "Scacchi" -> startChessGame(true) } }.setNegativeButton("No", null).show() } }

    private fun showGameOverNavi(win: Boolean) { runOnUiThread { AlertDialog.Builder(this).setTitle("Battaglia Navale").setMessage(if (win) "Hai Vinto!" else "Hai Perso!").setPositiveButton("OK") { _, _ -> returnToMainMenu() }.show() } }
    private fun updateNaviStatus() { naviStatusTextView?.text = if (isNaviPlacing) "Posiziona Navi (${shipSizes[currentShipIndex]} segmenti)" else (if (isNaviMyTurn) "Tocca a te!" else "Attendi...") }
    private fun canPlaceShip(r: Int, c: Int, sz: Int, h: Boolean, b: Array<IntArray>): Boolean { if (h) { if (c + sz > 10) return false; for (i in 0 until sz) if (b[r][c + i] > 0) return false } else { if (r + sz > 10) return false; for (i in 0 until sz) if (b[r + i][c] > 0) return false }; return true }
    private fun placeShip(r: Int, c: Int, sz: Int, h: Boolean, b: Array<IntArray>, m: MutableMap<Int, Int>, id: Int) { for (i in 0 until sz) if (h) b[r][c + i] = id + 1 else b[r + i][c] = id + 1; m[id + 1] = sz }
    private fun isShipSunk(id: Int, b: Array<IntArray>, s: Array<IntArray>): Boolean { for (r in 0..9) for (c in 0..9) if (b[r][c] == id && s[r][c] != 1) return false; return true }
    private fun getShipRect(id: Int, b: Array<IntArray>): Rect? { var minR = 10; var maxR = -1; var minC = 10; var maxC = -1; for (r in 0..9) for (c in 0..9) if (b[r][c] == id) { minR = minOf(minR, r); maxR = maxOf(maxR, r); minC = minOf(minC, c); maxC = maxOf(maxC, c) }; return if (maxR != -1) Rect(minC, minR, maxC, maxR) else null }
    private fun checkNaviGameOver(b: Array<IntArray>, s: Array<IntArray>): Boolean { var hit = 0; for (r in 0..9) for (c in 0..9) if (b[r][c] > 0 && s[r][c] == 1) hit++; return hit == totalSegments }
    private fun placeComputerShips() { var i = 0; while (i < shipSizes.size) { val r = (0..9).random(); val c = (0..9).random(); val h = (0..1).random() == 0; if (canPlaceShip(r, c, shipSizes[i], h, computerShips)) { placeShip(r, c, shipSizes[i], h, computerShips, computerShipIdToSize, i); i++ } } }
}
