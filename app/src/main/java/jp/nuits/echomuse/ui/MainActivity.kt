package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PhoneCall
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.TransitionDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import jp.nuits.echomuse.phone.IphoneNotices
import jp.nuits.echomuse.service.AxisStatus
import jp.nuits.echomuse.service.DisasterRules
import jp.nuits.echomuse.service.EarlyWarnings
import jp.nuits.echomuse.service.ChatAction
import jp.nuits.echomuse.service.ChatTargets
import jp.nuits.muse.protocol.CommandFailure
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import jp.nuits.echomuse.service.BubbleColor
import jp.nuits.echomuse.service.CallLimit
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.CardSettings
import jp.nuits.echomuse.service.SlideEntry
import jp.nuits.echomuse.service.CallTimeline
import jp.nuits.echomuse.service.RoomNoise
import jp.nuits.echomuse.service.startsCallNow
import jp.nuits.echomuse.service.wakeTestPrepares
import jp.nuits.echomuse.service.wakeThresholdNow
import jp.nuits.echomuse.service.CallVolume
import jp.nuits.echomuse.service.CameraAct
import jp.nuits.echomuse.service.CameraShot
import jp.nuits.echomuse.service.CommandPermissions
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.MediaAccessService
import jp.nuits.echomuse.service.Motion
import jp.nuits.echomuse.service.MotionSet
import jp.nuits.echomuse.service.MuseCamera
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.MusicLevel
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.echomuse.service.lightSensor
import jp.nuits.echomuse.service.StandbyDeck
import jp.nuits.echomuse.service.WakeLevels
import jp.nuits.echomuse.service.WakeWord
import jp.nuits.echomuse.service.noCall
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.GadgetStateStore
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null
    private var blinkJob: Job? = null
    private val colon = ColonSpan()
    /** The clocks that could not be seen when [colon] changed, so they still have to be drawn again. */
    private val staleClocks = mutableSetOf<TextView>()

    private lateinit var rootFrame: FrameLayout
    private var commandBanner: TextView? = null
    private lateinit var dimScrimView: View

    private lateinit var standbyContainer: FrameLayout
    private lateinit var suspendedPanel: FrameLayout
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var settingsList: FrameLayout
    private lateinit var settingsScroll: ScrollView

    private lateinit var micState: TextView
    private lateinit var talk: TextView
    private lateinit var walk: StandbyMotion
    private lateinit var standbyScenery: ImageView
    private lateinit var standbyPictureShade: View
    private lateinit var suspendedScenery: ImageView
    private lateinit var callScenery: ImageView
    private var backgroundChoice = ""
    private var backgroundPicture: File? = null
    private var backgroundDue = Long.MAX_VALUE
    private var backgroundJob: Job? = null
    private var glassJob: Job? = null
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var callClock: TextView
    private lateinit var callDate: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var standbyNightBtn: TextView
    private lateinit var standbyAutoCallBtn: TextView
    private lateinit var standbyRing: MuseRingView
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    /** Lies on standbyAvatarVideo for fades, as in calls. */
    private lateinit var standbyAvatarVideoTop: TextureView
    /** The clip from Muse on the standby screen, or null for the official one. */
    private var motion: Motion? = null
    private var nextMotionAt = 0L
    /** The start of the clip that comes after a call, so that the avatar of the call is not seen until it plays. */
    private var poster: Poster? = null
    private var posterJob: Job? = null
    private val rest = RestTimer()
    /** The same for the settings, which a forgotten touch must not leave open. */
    private val settingsRest = RestTimer()
    /** The clip asked for with adb that has had its turn, and the end of that turn. */
    private var shownOrder: Motion? = null
    private var orderUntil = 0L
    /** When music was last heard on the standby screen. */
    private var musicAt = -MUSIC_GAP_MS
    private lateinit var standbyPrimaryTitle: TextView

    private lateinit var callHeaderText: TextView
    private lateinit var callHangup: TextView
    private lateinit var callRing: MuseRingView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callVideoBackdrop: View
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionBubbles: CaptionBubbles
    /** A picture or a card is on the call screen, with the captions below it. */
    private var callPictureShown = false
    private lateinit var callCards: CallCards
    private lateinit var callCameraView: CallCameraView
    private lateinit var cameraSwitch: android.widget.Switch
    private lateinit var remoteCameraSwitch: android.widget.Switch
    private lateinit var remoteCameraRow: View
    private lateinit var ongoingSoundRow: View
    private lateinit var ongoingSoundBar: SeekBar
    private lateinit var ongoingSoundValue: TextView
    private lateinit var roomSoundView: TextView
    private lateinit var quietTimeRow: View
    private lateinit var quietTimeBar: SeekBar
    private lateinit var quietTimeValue: TextView
    private lateinit var callBodyFrame: FrameLayout
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var callMode: TextView
    private lateinit var callTimer: CallTimer

    private var loadedStillKey: String? = null
    private var loadedStillBitmap: Bitmap? = null
    private lateinit var callAvatarVideo: TextureView
    /** Lies on callAvatarVideo, so two clips can be seen during a fade. */
    private lateinit var callAvatarVideoTop: TextureView
    private var clip: Clip? = null
    /** The [CameraAct] whose clip did not play. */
    private var failedAct: Long? = null
    /** The clip for the phone that did not play. The next call tries it again. */
    private var failedPhone: File? = null
    private var fadingClip: Clip? = null
    private var liveKeyer: KeyedVideo? = null
    private var liveKeyed = false
    private var keyingFailed = false
    private var resumed = false
    private var started = false
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var autoNightSwitch: android.widget.Switch
    private lateinit var talkButtonSwitch: android.widget.Switch
    private lateinit var autoCallsSwitch: android.widget.Switch
    private lateinit var wakePausesSwitch: android.widget.Switch
    private lateinit var holdsMicSwitch: android.widget.Switch
    private lateinit var readsIphoneSwitch: android.widget.Switch
    private lateinit var checksNumbersSwitch: android.widget.Switch
    private lateinit var wakeWordButton: TextView
    private lateinit var chatButton: TextView
    private lateinit var chatLabel: TextView
    private var chatDialog: AlertDialog? = null
    private lateinit var modeButtons: List<TextView>
    private lateinit var limitButtons: List<TextView>
    private lateinit var sensitivityRow: LinearLayout
    private lateinit var sensitivityValue: TextView
    private lateinit var sensitivityNote: TextView
    private lateinit var callMusicBar: SeekBar
    private lateinit var callMusicValue: TextView
    private lateinit var voiceBoostBar: SeekBar
    private lateinit var voiceBoostValue: TextView
    private lateinit var transparencyBar: SeekBar
    private lateinit var transparencyValue: TextView
    private lateinit var backgroundValue: TextView
    private lateinit var tuning: WakeTuning
    private lateinit var backgroundPicker: BackgroundPicker
    private lateinit var motionsSwitch: android.widget.Switch
    private lateinit var motionsValue: TextView
    private lateinit var motionsNote: TextView
    private class SpecialRow(val note: TextView, val make: TextView, val delete: TextView)
    private val specialNames = mapOf(
        Motion.Kind.PHOTO to R.string.settings_special_photo, Motion.Kind.VIDEO to R.string.settings_special_video,
        Motion.Kind.RINGING to R.string.settings_special_ringing, Motion.Kind.ON_PHONE to R.string.settings_special_on_phone,
    )
    private lateinit var specialRows: Map<Motion.Kind, SpecialRow>
    private lateinit var avatarColorButtons: List<TextView>
    private lateinit var bubbleColorButtons: List<View>
    private lateinit var cardsSwitch: android.widget.Switch
    /** The rows that count only while the cards are on. */
    private lateinit var cardRows: List<View>
    private lateinit var cardSecondsButtons: List<TextView>
    private lateinit var cardKinds: TextView
    private lateinit var cardPicker: CardPicker
    private lateinit var keptCards: KeptCardsPanel
    private lateinit var weatherSwitch: android.widget.Switch
    private lateinit var axisValue: TextView
    private lateinit var earlyWarningView: EarlyWarningView
    /** A call of the iPhone is on the screen, or its end is. */
    private var phoneShown = false
    /** [phoneShown] because of a call. */
    private var phoneOn = false
    private lateinit var earlyFromBar: SeekBar
    private lateinit var earlyFromValue: TextView
    private lateinit var quakeFromBar: SeekBar
    private lateinit var quakeFromValue: TextView
    private lateinit var quakeNightFromBar: SeekBar
    private lateinit var quakeNightFromValue: TextView
    private lateinit var earlySoundSwitch: android.widget.Switch
    private lateinit var regionCode: TextView
    private lateinit var regionValue: TextView
    private lateinit var regionPicker: RegionPicker
    private lateinit var noticeAppsPanel: NoticeAppsPanel
    private lateinit var noticeAppsButton: TextView
    private lateinit var noticeVolumeRow: View
    private lateinit var noticeVolumeNote: TextView
    private lateinit var noticeVolumeBar: SeekBar
    private lateinit var noticeVolumeValue: TextView
    private lateinit var iphoneGroup: View
    private lateinit var phoneReachSwitch: android.widget.Switch
    private var phoneMusicButton: TextView? = null
    private lateinit var weatherCard: WeatherCard
    private lateinit var musicCard: MusicCard
    private lateinit var noticeCard: NoticeCard
    private lateinit var talkCard: TalkCard
    private lateinit var iphoneCard: IphoneCard
    private lateinit var noticeDetail: NoticeDetail
    private lateinit var noticeRing: MuseRingView
    private val musicLevel = MusicLevel()
    private lateinit var standbyRims: List<View>
    private lateinit var standbyDeck: StandbyDeckView
    private lateinit var cardMic: TextView
    private lateinit var cardAutoCallBtn: TextView
    private lateinit var standbyBesideCard: List<View>
    /** What the standby screen has only without a card. */
    private lateinit var standbyWithoutCard: List<View>
    /** The weather, the music and the notices below the large clock. */
    private lateinit var standbyLower: View
    /** Moves the parts of the standby screen to their places without a card or beside it. */
    private lateinit var arrangeStandby: (Boolean) -> Unit
    private lateinit var placePortrait: (Boolean) -> Unit
    /** Without the button, the avatar stands in the middle of the room for both. */
    private var talkHidden = false
    private var besideCard = false
    private lateinit var standbyChange: StandbyChange
    private var noticeWasOpen = false
    private var clockTouched = false
    /** The card that a finger brings to the screen without one, and the side from which it comes. It is not in the state before the finger has gone. */
    private var brought: Pair<Drawable, Int>? = null
    /** The finger has gone back, so the screen without a card is there already. */
    private var wentBack = false
    private fun presets(levels: WakeLevels) = mapOf(
        levels.low to R.string.settings_sensitivity_low,
        levels.default to R.string.settings_sensitivity_default,
        levels.high to R.string.settings_sensitivity_high,
    )

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""
    private var lastRenderedUserParts = emptyList<IntRange>()
    private var lastRenderedReactions = emptyList<IntRange>()
    private var lastRenderedWaiting: IntRange? = null
    private var lastRenderedBubbleColor: BubbleColor? = null
    private var lastRenderedThinking = false

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private const val REQ_PERMISSIONS = 2001
        private const val REQ_PICTURES = 2002
        private const val REQ_CAMERA = 2003
        /** For a button that is on but has nothing to do for now. */
        private const val RESTING = 0xFFA3AEC4.toInt()
        private const val SCENERY_WIDTH = CardGlass.WIDTH
        private const val NOTE_LINES = 3
        private const val SCENERY_HEIGHT = CardGlass.HEIGHT
        /** The size of the captions below a card, as a part of the usual one. */
        private const val SMALL_CAPTIONS = .8f
        /** The width of what is to the left of them. */
        private const val BESIDE_CAPTIONS = 176
        /** What the icon and the margins leave of the 272 px button. */
        private const val TALK_ROOM = 204f
        /** The same for the button of 178 px. */
        private const val TALK_ROOM_BESIDE_CARD = 124f
        /** The circle of the button for the calls beside a card. */
        private const val CARD_AUTO_CALL = 40
        private const val SETTINGS_ROW = 52
        private const val BACKGROUND_INTERVAL_MS = 5 * 60_000L
        private const val BACKGROUND_RETRY_MS = 60_000L
        /** Diameter of the avatar on the call screen before scaling. */
        private const val CALL_AVATAR = 420
        private const val MOTION_INTERVAL_MS = 2 * 60_000L
        private const val SLEEP_AFTER_MS = 20 * 60_000L
        /** Between two tracks, some phones stop for a moment. */
        private const val MUSIC_GAP_MS = 5_000L
        private const val SETTINGS_REST_MS = 2 * 60_000L
        private const val FADE_MS = 300L
        /** A clip for the camera that starts later than this skips ahead. */
        private const val ACT_LATE_MS = 250L
        /** The start sound swells for half a second and rings out in one more. */
        private const val START_FADE_MS = 1_200L
        /** The empty share of ic_mic on its left. */
        private const val MIC_BLANK = 4.05f / 24
        /** Android does not draw a fully transparent view, so it would never get its first frame. */
        private const val HIDDEN = 0.01f
    }

    private var volumeToast: Toast? = null
    private var startCover: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        buildLayout()
        applyImmersiveFullscreen()
        window.decorView.post { applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                renderState(st)
            }
        }
        clockJob = uiScope.launch {
            while (isActive) {
                updateClockText()
                refreshBackground(EchoMuseRuntime.state.value)
                changeMotion(EchoMuseRuntime.state.value)
                if (settingsOverlay.visibility == View.VISIBLE) showRoomSound()
                leaveIdleSettings(EchoMuseRuntime.state.value, SystemClock.elapsedRealtime())
                if (!standbyChange.running) walk.tick(standbyContainer.isShown && !phoneShown && hasWindowFocus() && settingsOverlay.visibility != View.VISIBLE,
                    EchoMuseRuntime.state.value.nightDimEnabled)
                delay(1000L)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        applyImmersiveFullscreen()
    }

    private fun ensureScreenUnlockedAndAwake() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStart() {
        super.onStart()
        started = true
        tellStandby()
        blinkColon()
    }

    override fun onStop() {
        started = false
        tellStandby()
        blinkJob?.cancel()
        blinkJob = null
        showColon(true)
        super.onStop()
    }

    /** The cards begin again after the user returns to the standby screen. */
    private fun tellStandby() = (settingsOverlay.visibility == View.VISIBLE).let { EchoMuseRuntime.setScreen(started && !it, started && it) }

    override fun onResume() {
        super.onResume()
        resumed = true
        renderState(EchoMuseRuntime.state.value)
        applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
        val permissions = EchoMuseRuntime.commandPermissions
        permissions.openSettings = ::openCommandSettings
        val command = permissions.takeOnReturn() ?: return
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                command.retry(SystemClock.elapsedRealtime(), this@MainActivity) { name, params, owner ->
                    EchoMuseRuntime.executeDeviceCommand(name, params, owner)
                }
            }
            showCommandResult(message)
        }
    }

    private fun openCommandSettings(command: CommandPermissions.Pending): Boolean {
        val intent = if (command.brightness) {
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(this, MediaAccessService::class.java).flattenToString(),
            )
        }
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun showCommandResult(message: String) {
        commandBanner?.let { rootFrame.removeView(it) }
        val banner = label(message, 23, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 25f)
            setPadding(24, 12, 24, 12)
            maxWidth = 864
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        commandBanner = banner
        val layout = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        layout.bottomMargin = 32
        rootFrame.addView(banner, layout)
        banner.postDelayed({
            if (commandBanner === banner) {
                rootFrame.removeView(banner)
                commandBanner = null
            }
        }, 5_000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    /** The volume keys change the volume of Echo Muse, and the music follows it. An iPhone call keeps them for itself. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (!up && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return super.dispatchKeyEvent(event)
        val st = EchoMuseRuntime.state.value
        if (st.phone != null && st.callPhase == CallPhase.IDLE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) CallVolume.step(this, up)?.let { percent ->
            volumeToast?.cancel()
            volumeToast = Toast.makeText(this, getString(R.string.call_volume, percent), Toast.LENGTH_SHORT).also { it.show() }
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility != View.VISIBLE && (standbyDeck.phoneBack() || callCards.back())) return
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            if (tuning.visibility == View.VISIBLE) EchoMuseRuntime.endWakeTuning()
            else if (backgroundPicker.visibility == View.VISIBLE) backgroundPicker.back()
            else if (regionPicker.visibility == View.VISIBLE) regionPicker.visibility = View.GONE
            else if (noticeAppsPanel.visibility == View.VISIBLE) noticeAppsPanel.visibility = View.GONE
            else if (cardPicker.visibility == View.VISIBLE) cardPicker.visibility = View.GONE
            else if (keptCards.visibility == View.VISIBLE) keptCards.close()
            else settingsOverlay.visibility = View.GONE
            return
        }
        val st = EchoMuseRuntime.state.value
        if (st.openNotice != null) return EchoMuseRuntime.leaveNotice()
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Ignore Back on STANDBY so the resident display never leaves the screen.
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        if (EchoMuseRuntime.state.value.wakeTuning) EchoMuseRuntime.endWakeTuning()
        EchoMuseRuntime.commandPermissions.openSettings = null
        resumed = false
        musicLevel.listen(false)
        super.onPause()
        walk.stop()
        standbyChange.settle()
        releaseClip()
    }

    override fun onDestroy() {
        musicLevel.end()
        releaseClip()
        releaseLiveVideo()
        clockJob?.cancel()
        chatDialog?.dismiss()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PICTURES) backgroundPicker.refresh()
        if (requestCode == REQ_CAMERA) {
            if (MuseCamera.allowed(this)) EchoMuseRuntime.setCameraEnabled(true)
            else showCommandResult(getString(R.string.camera_permission_denied))
        }
        EchoMuseRuntime.refreshPermissions()
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        suspendedPanel = buildSuspendedLayout()
        settingsList = buildSettingsList()
        tuning = WakeTuning()
        backgroundPicker = BackgroundPicker()
        regionPicker = RegionPicker(this, uiScope)
        noticeAppsPanel = NoticeAppsPanel(this, EchoMuseRuntime::setNoticeApp, ::confirmClearNoticeApps)
        cardPicker = CardPicker(this) { kind, on -> EchoMuseRuntime.setCards { it.copy(kinds = if (on) it.kinds + kind else it.kinds - kind) } }
        keptCards = KeptCardsPanel(this, uiScope, { photos -> if (photos) EchoMuseRuntime.keptPhotos else EchoMuseRuntime.keptSlides }, confirm = ::confirmDeleteCard)
        settingsOverlay = object : FrameLayout(this) {
            override fun onVisibilityChanged(changedView: View, visibility: Int) {
                super.onVisibilityChanged(changedView, visibility)
                tellStandby()
            }
        }.apply {
            visibility = View.GONE
            addView(settingsList, MATCH_PARENT, MATCH_PARENT)
            addView(tuning, MATCH_PARENT, MATCH_PARENT)
            addView(backgroundPicker, MATCH_PARENT, MATCH_PARENT)
            addView(regionPicker, MATCH_PARENT, MATCH_PARENT)
            addView(noticeAppsPanel, MATCH_PARENT, MATCH_PARENT)
            addView(cardPicker, MATCH_PARENT, MATCH_PARENT)
            addView(keptCards, MATCH_PARENT, MATCH_PARENT)
        }

        showGlass(getDrawable(R.drawable.lake)!!)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(suspendedPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        earlyWarningView = EarlyWarningView(this).apply {
            visibility = View.GONE
            setOnClickListener { EchoMuseRuntime.dismissEarlyWarning() }
        }
        rootFrame.addView(earlyWarningView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Not over a screen that has been there before, for example after the activity was created again.
        if (EchoMuseRuntime.state.value.starting) {
            startCover = View(this).apply {
                setBackgroundColor(Color.BLACK)
                // Nobody should press a button that cannot be seen.
                setOnClickListener { EchoMuseRuntime.showScreen("touched") }
            }
            rootFrame.addView(startCover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        setContentView(rootFrame)
        // A clock that comes into view again gets the colon of now in the same frame.
        rootFrame.viewTreeObserver.addOnPreDrawListener {
            redrawColon()
            true
        }
        updateClockText()
    }

    /** Fades the screen in with the start sound, or faster if something needs the attention. */
    private fun liftStartCover(st: EchoMuseUiState) {
        val cover = startCover ?: return
        if (st.starting) return
        startCover = null
        cover.isClickable = false
        val urgent = !st.noCall || st.earlyWarning != null || st.alertPanel != null
        cover.animate().alpha(0f).setDuration(if (urgent) FADE_MS else START_FADE_MS).withEndAction { rootFrame.removeView(cover) }
    }

    private val mint = 0xFF9AF4E3.toInt()
    private val ink = 0xFF072E36.toInt()
    // Dark enough for a white text or icon.
    private val talkFill = PhoneCard.TALK
    private val stopFill = 0xFFB98500.toInt()
    private val endFill = 0xFFC9414B.toInt()

    private fun noteLines(note: String): String {
        val lines = note.lines().filter { it.isNotBlank() }
        return lines.joinToString(if (lines.size > NOTE_LINES) "  " else "\n")
    }

    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
        val image = getDrawable(id)!!.mutate()
        image.setTint(color)
        image.setBounds(0, 0, size, size)
        compoundDrawablePadding = 10
        setCompoundDrawables(image, null, null, null)
    }

    // Pixel coordinates match the fixed 960x480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        icon(id, 26)
        setPadding(14, 0, 14, 0)
        contentDescription = description
        setOnClickListener { action() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        settingsRest.restart()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            walk.touch(true)
            rest.restart()
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            walk.touch(false)
        }
        return handled
    }

    private fun buildSuspendedLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        suspendedScenery = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        addView(suspendedScenery, MATCH_PARENT, MATCH_PARENT)
        addView(View(context).apply { setBackgroundColor(0xB509152D.toInt()) }, MATCH_PARENT, MATCH_PARENT)
        place(label(getString(R.string.app_name), 24, true).apply {
            icon(R.drawable.ic_wave, 34, mint)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
        }, 36, 24, 240, 54)
        place(roundButton(R.drawable.ic_gear, getString(R.string.cd_settings)) {
            openSettings()
        }, 866, 24, 54, 54)
        place(label(getString(R.string.suspended_title), 46, true), 0, 91, 960, 66)
        place(label(getString(R.string.suspended_subtitle), 30), 0, 170, 960, 54)
        place(label("muse.ai", 88, true).apply { setTextColor(mint) }, 0, 230, 960, 114)
        place(label(getString(R.string.suspended_footer), 24), 0, 383, 960, 48)
    }

    /** Darkens the scenery behind a clock on the left. */
    private fun clockShade() = View(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(0x000A1536, 0x4F0A1536, 0x5E0B1639))
    }

    private fun buildStandbyLayout() = FrameLayout(this).apply {
        standbyScenery = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.FIT_XY
            translationX = 55f
        }
        place(standbyScenery, -67, -34, SCENERY_WIDTH, SCENERY_HEIGHT)
        // Pictures can be bright, so darken them behind the white clock.
        standbyPictureShade = clockShade().apply { visibility = View.GONE }
        place(standbyPictureShade, 0, 0, 720, 480)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x4F0A1536, 0x5E0B1639))
            alpha = 0f
        }
        place(shade, 240, 0, 720, 480)
        val panel = PlainStandby(
            context, EchoMuseRuntime.cardsBeside, { !besideCard && !standbyChange.running && StandbyDeck.shown(EchoMuseRuntime.state.value) },
            ::bringCard, { standbyChange.drag(it) }, { standbyChange.holding }, { standbyChange.release(it) },
        ).apply { clipChildren = false }
        addView(panel, MATCH_PARENT, MATCH_PARENT)
        val openNotice = {
            EchoMuseRuntime.state.value.standbyNotices.firstOrNull()?.let(EchoMuseRuntime::openNotice)
            Unit
        }
        noticeDetail = NoticeDetail(context, { EchoMuseRuntime.touchCard(null) }, EchoMuseRuntime::leaveNotice, EchoMuseRuntime::confirmNotice, EchoMuseRuntime::openNotice)
        standbyDeck = StandbyDeckView(context, EchoMuseRuntime::touchCard, openNotice, ::closeNotice, noticeDetail,
            EchoMuseRuntime::continueTalk, EchoMuseRuntime::closeTalk, EchoMuseRuntime::closeIphoneNotice, { EchoMuseRuntime.phone }, { EchoMuseRuntime.phone }, EchoMuseRuntime::closeDial, EchoMuseRuntime.cardsBeside).apply { visibility = View.GONE }
        // It fades with the whole screen as its room, so that the shadow is not cut off.
        val deckRoom = FrameLayout(context).apply { clipChildren = false }
        deckRoom.place(standbyDeck, 206, 0, StandbyDeckView.WIDTH, 480)
        panel.addView(deckRoom, MATCH_PARENT, MATCH_PARENT)
        val ghost = ImageView(context).apply { visibility = View.GONE }
        panel.addView(ghost, MATCH_PARENT, MATCH_PARENT)
        val brand = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            chatLabel = label(getString(R.string.app_name), 24, true).apply {
                icon(R.drawable.ic_wave, 34, mint)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(chatLabel, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            micState = label("", 17, true).apply { setPadding(12, 0, 0, 0) }
            addView(micState)
        }
        panel.place(brand, 40, 28, 232, 54)
        standbyAutoCallBtn = roundButton(R.drawable.ic_auto_call, getString(R.string.cd_auto_calls_on)) { EchoMuseRuntime.toggleAutoCalls() }
        panel.place(standbyAutoCallBtn, 288, 28, 54, 54)
        standbyNightBtn = roundButton(R.drawable.ic_moon, getString(R.string.cd_night_mode)) { EchoMuseRuntime.toggleNightDim() }
        panel.place(standbyNightBtn, 356, 28, 54, 54)
        val gear = roundButton(R.drawable.ic_gear, getString(R.string.cd_settings)) {
            walk.stop()
            standbyChange.settle()
            openSettings()
        }
        panel.place(gear, 424, 28, 54, 54)
        val dateAndNote = LinearLayout(context)
        val clock = FrameLayout(context).apply {
            clipChildren = false
            clockTextView = label("", 144).apply {
                typeface = resources.getFont(R.font.clock)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(clockTextView, 0, 0, 440, 170)
            dateTextView = label("", 26).apply {
                maxLines = 1
                isFallbackLineSpacing = false
            }
            // Three lines fit between the clock and the cards. A longer note gets smaller and then ends with "…".
            pinnedNoticeView = label("", 17).apply {
                gravity = Gravity.START or Gravity.TOP
                maxLines = NOTE_LINES
                ellipsize = TextUtils.TruncateAt.END
                isFallbackLineSpacing = false
                setLineSpacing(2f, 1f)
                setAutoSizeTextTypeUniformWithConfiguration(15, 17, 1, TypedValue.COMPLEX_UNIT_PX)
            }
            // The first line starts at the top of the date, so that the date stays in place with any number of lines.
            dateAndNote.apply {
                addView(dateTextView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(pinnedNoticeView, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = 20 })
            }
            place(dateAndNote, 9, 174, 451, 68)
        }
        // The clock moves 442 px to the right when Muse goes left, so a wider one would leave the screen.
        panel.place(clock, 35, 92, 460, 256)
        clock.pivotY = 105f
        clock.pivotX = 172f
        // The avatar and the button below it move together.
        val muse = FrameLayout(context).apply { clipChildren = false }
        panel.place(muse, 620, 16, 300, 318)
        val portrait = FrameLayout(context).apply {
            clipChildren = false
        }
        muse.place(portrait, 26, 0, 248, 248)
        // The two rings stay visible at any transparency. They reach 1 px under the circle to leave no gap.
        val halo = View(context).apply { background = roundedBg(Color.TRANSPARENT, 124f, 0x17FFFFFF, 9) }
        portrait.addView(halo, MATCH_PARENT, MATCH_PARENT)
        val rim = View(context).apply { background = roundedBg(Color.TRANSPARENT, 119f, 0x75FFFFFF, 4) }
        portrait.place(rim, 5, 5, 238, 238)
        standbyRing = MuseRingView(context, MuseRingView.STANDBY_RIM, MuseRingView.STANDBY_MARGIN).apply { level = musicLevel::now }
        portrait.addView(standbyRing, MATCH_PARENT, MATCH_PARENT)
        // As thick as in a call, around the same circle.
        noticeRing = MuseRingView(context, MuseRingView.CALL_RIM).apply { visibility = View.GONE }
        val edge = MuseRingView.MARGIN - MuseRingView.STANDBY_MARGIN
        portrait.place(noticeRing, -edge, -edge, 248 + 2 * edge, 248 + 2 * edge)
        standbyRims = listOf(rim, standbyRing)
        standbyPrimaryCard = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - width / 2f, event.y - height / 2f) > width / 2f) return false
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            background = roundedBg(Color.WHITE, 116f)
            outlineProvider = roundedOutline(116f)
            clipToOutline = true
        }
        portrait.place(standbyPrimaryCard, 8, 8, 232, 232)
        standbyAvatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, 10, 21, 212, 212)
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, 10, 21, 212, 212)
        standbyAvatarVideoTop = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideoTop, 10, 21, 212, 212)
        standbyPrimaryTitle = label("", 20, true).apply {
            setTextColor(ink)
            setAutoSizeTextTypeUniformWithConfiguration(11, 20, 1, TypedValue.COMPLEX_UNIT_PX)
        }
        standbyPrimaryCard.place(standbyPrimaryTitle, 28, 46, 176, 140)
        talk = label("", 24, true).apply {
            maxLines = 2
            // Without the second click sound of performClick.
            setOnClickListener { standbyPrimaryCard.callOnClick() }
        }
        muse.place(talk, 14, 258, 272, 60)
        // The cards stay in place, so that the music buttons are always where the hand expects them.
        val lower = FrameLayout(context)
        panel.addView(lower, MATCH_PARENT, MATCH_PARENT)
        weatherCard = WeatherCard(context) { openSettings(); regionPicker.open() }
        lower.place(weatherCard, WeatherCard.LEFT, 352, WeatherCard.WIDE, 104)
        lower.place(weatherCard.credit, WeatherCard.LEFT, 459, WeatherCard.WIDE, 18)
        musicCard = MusicCard(context)
        lower.place(musicCard, MusicCard.BESIDE_WEATHER, 352, MusicCard.WIDTH, 104)
        noticeCard = NoticeCard(context, openNotice, ::closeNotice)
        lower.place(noticeCard, WeatherCard.LEFT, 352, WeatherCard.WIDE, 104)
        talkCard = TalkCard(context, EchoMuseRuntime::continueTalk, EchoMuseRuntime::closeTalk)
        lower.place(talkCard, WeatherCard.LEFT, 352, WeatherCard.WIDE, 104)
        iphoneCard = IphoneCard(context, EchoMuseRuntime::closeIphoneNotice)
        lower.place(iphoneCard, WeatherCard.LEFT, 352, WeatherCard.WIDE, 104)
        // It only shows the state, because the switch of the microphone is on the device. So it has no circle like the buttons.
        cardMic = label("", 1).apply {
            setPadding(12, 0, 12, 0)
            visibility = View.GONE
        }
        panel.addView(cardMic)
        // At the lower right of the avatar, on both sides of the screen. Its circle is small enough to keep the same distance
        // to the ring of a notice and to the button below. A touch counts as far around it as on the other round buttons.
        cardAutoCallBtn = roundButton(R.drawable.ic_auto_call, getString(R.string.cd_auto_calls_on)) { EchoMuseRuntime.toggleAutoCalls() }.apply {
            visibility = View.GONE
        }
        muse.place(cardAutoCallBtn, 192, 191, 54, 54)
        walk = StandbyMotion(panel, standbyScenery, shade, standbyPictureShade, muse, clock, listOf(gear, standbyNightBtn, standbyAutoCallBtn, cardMic, brand), standbyDeck)
        standbyLower = lower
        standbyWithoutCard = listOf(lower, brand, pinnedNoticeView, standbyAutoCallBtn)
        standbyBesideCard = listOf(standbyDeck, cardMic, cardAutoCallBtn)
        val textSize = { view: View -> (view as TextView).textSize }
        standbyChange = StandbyChange(panel, ghost, muse, talk, listOf(
            StandbyChange.Part(clockTextView, clockTextView, StandbyChange.Anchor.LEFT, textSize),
            StandbyChange.Part(dateTextView, dateTextView, StandbyChange.Anchor.LEFT, textSize),
            StandbyChange.Part(portrait, portrait) { standbyPrimaryCard.scaleX },
            StandbyChange.Part(standbyNightBtn, standbyNightBtn),
            StandbyChange.Part(gear, gear),
            StandbyChange.Part(cardMic, micState, StandbyChange.Anchor.ICON) { if (it === cardMic) 30f else 25f },
            StandbyChange.Part(cardAutoCallBtn, standbyAutoCallBtn) { if (it === cardAutoCallBtn) CARD_AUTO_CALL.toFloat() else 54f },
        ), card = listOf(deckRoom), plain = listOf(lower, chatLabel, pinnedNoticeView))
        placePortrait = { card ->
            // Beside a card, the avatar has the same place as in a call and for a picture, with or without the button.
            portrait.layoutParams = (portrait.layoutParams as FrameLayout.LayoutParams).apply { topMargin = if (talkHidden && !card) 35 else 0 }
        }
        arrangeStandby = { card ->
            fun View.at(x: Int, y: Int, w: Int, h: Int) {
                layoutParams = FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y }
            }
            // The middle of the portrait stays in place.
            fun View.around(size: Int) = at(124 - size / 2, 124 - size / 2, size, size)
            // Beside a card there is room for three icons only, so the one for the calls is at the avatar.
            listOf(if (card) cardMic else standbyAutoCallBtn, standbyNightBtn, gear).forEachIndexed { i, button ->
                if (card) button.at(18 + 62 * i, 16, 54, 54) else button.at(288 + 68 * i, 28, 54, 54)
            }
            // The digits have some room of their own above and on the left.
            if (card) clock.at(18, 86, 178, 102) else clock.at(35, 92, 460, 256)
            // Beside a card, a touch leads to the screen without one.
            clock.setOnClickListener {
                if (phoneOn) return@setOnClickListener
                EchoMuseRuntime.closeDial()
                clockTouched = true
                EchoMuseRuntime.putCardAway()
            }
            clock.isClickable = card
            if (card) clockTextView.at(-4, -20, 190, 108) else clockTextView.at(0, 0, 440, 170)
            if (card) dateAndNote.at(0, 74, 178, 28) else dateAndNote.at(9, 174, 451, 68)
            clockTextView.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (card) 72f else 144f)
            dateTextView.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (card) 20f else 26f)
            // The avatar has the size and place that it has beside a panel in a call.
            val size = if (card) 150 else 232
            if (card) muse.at(-43, 167, 300, 318) else muse.at(620, 16, 300, 318)
            placePortrait(card)
            standbyPrimaryCard.scaleX = size / 232f
            standbyPrimaryCard.scaleY = size / 232f
            halo.around(size + 16)
            rim.around(size + 6)
            standbyRing.around(size + 2 * MuseRingView.STANDBY_MARGIN)
            noticeRing.around(size + 2 * MuseRingView.MARGIN)
            // The faint edge of the box beside it seems to end 1px higher, so the button does.
            if (card) talk.at(61, 246, 178, 54) else talk.at(14, 258, 272, 60)
            // It shrinks with the avatar.
            standbyPrimaryTitle.setAutoSizeTextTypeUniformWithConfiguration(if (card) 17 else 11, if (card) 28 else 20, 1, TypedValue.COMPLEX_UNIT_PX)
            walk.arrange(card)
        }
    }

    private fun buildCallLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        callScenery = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.FIT_XY
        }
        place(callScenery, -67, -34, SCENERY_WIDTH, SCENERY_HEIGHT)
        // The same shade as on the standby screen with its clock on the left, and no other one.
        place(clockShade(), 0, 0, 720, 480)
        // The text starts at the outer edge of the ring around the avatar. It keeps its place in every state of the call.
        callClock = label("", 52).apply {
            typeface = resources.getFont(R.font.clock)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        place(callClock, 14, 2, 212, 78)
        callDate = label("", 19).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        place(callDate, 15, 69, 212, 26)
        // The kind of the call and its time, at the bottom of the screen, so that a state of two lines fits above it.
        val callInfo = LinearLayout(context) // Aligns the baselines, as long as its gravity is at the top.
        callMode = label("", 18).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CallTimer.SIZE)
            setTextColor(CallTimer.NORMAL)
            maxLines = 1
        }
        callInfo.addView(callMode)
        callTimer = CallTimer(context)
        callInfo.addView(callTimer, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 12 })
        place(callInfo, 15, 448, 445, 24)
        val orb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 396f
            setGradientCenter(.65f, .28f)
            colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
        }
        callBodyFrame = FrameLayout(context).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
        }
        callRing = MuseRingView(context, MuseRingView.CALL_RIM).apply { level = EchoMuseRuntime.voiceLevel::now }
        addView(callRing)
        place(callBodyFrame, 30, 30, CALL_AVATAR, CALL_AVATAR)
        callLiveVideoView = TextureView(context).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    bindLiveVideo(st, w, h, avatarTransparency(EchoMuseRuntime.state.value) > 0)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    releaseLiveVideo()
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        callLiveVideoView.isOpaque = false
        callVideoBackdrop = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(callVideoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        callAvatarVideoTop = avatarVideo()
        callBodyFrame.place(callAvatarVideoTop, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(context).apply { background = orb }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", 23, true).apply {
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(mint)
        }
        place(callHeaderText, 15, 386, 445, 46)
        captionScrollView = ScrollView(context).apply {
            // Keeps the scrollbar in the right padding, clear of the caption text.
            setPadding(0, 0, 20, 4)
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
            // Only while the user scrolls. New captions scroll by themselves and need none.
            isVerticalScrollBarEnabled = false
            // Lets a hint stand in the middle.
            isFillViewport = true
            setFadingEdgeLength(20)
            pivotX = 0f
            pivotY = 0f
            setOnTouchListener { v, ev ->
                // A touch at the bottom leaves nothing newer to jump to.
                if (ev.action != MotionEvent.ACTION_CANCEL && v.canScrollVertically(1)) {
                    userScrolledUp = true
                    v.isVerticalScrollBarEnabled = true
                    // It would cover the card.
                    jumpLatestBtn.visibility = if (callPictureShown) View.GONE else View.VISIBLE
                    captionBubbles.room = null
                    scheduleAutoScrollResume()
                }
                false
            }
            // Also catches a fling that reaches the bottom after the finger has left.
            setOnScrollChangeListener { v, _, _, _, _ ->
                if (userScrolledUp && !v.canScrollVertically(1)) followCaptions()
            }
            // At once, as the captions change their place and size when a card comes or goes.
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop && !userScrolledUp) scrollTo(0, captionBubbles.height)
            }
            captionBubbles = CaptionBubbles(context)
            addView(captionBubbles, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        // Behind the cards, so that their shadow falls on it.
        place(captionScrollView, 0, 0, 0, 0)
        callCards = CallCards(context, EchoMuseRuntime::openDashboard, EchoMuseRuntime.cardsBeside, { EchoMuseRuntime.phone }, EchoMuseRuntime::closeDial)
        val room = CallPictureView.ROOM
        place(callCards, 206 - room, 16 - room, MusePictures.WIDTH + 2 * room, MusePictures.HEIGHT + 2 * room)
        callCameraView = CallCameraView(context, MusePictures.HEIGHT, { EchoMuseRuntime.camera.screen = it }) { EchoMuseRuntime.camera.stop() }
        val cameraWidth = CallCameraView.widthFor(MusePictures.HEIGHT)
        place(
            callCameraView, 206 + (MusePictures.WIDTH - cameraWidth) / 2 - room, 16 - room,
            cameraWidth + 2 * room, MusePictures.HEIGHT + 2 * room,
        )
        jumpLatestBtn = TextView(context).apply {
            text = getString(R.string.call_jump_latest)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                followCaptions()
                captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        place(jumpLatestBtn, 739, 334, 176, 54)
        bargeInBtn = roundButton(R.drawable.ic_stop, getString(R.string.call_barge_in)) {
            if (EchoMuseRuntime.state.value.canInterrupt) EchoMuseRuntime.bargeInCall()
        }.apply {
            background = roundedBg(stopFill, 32f)
            icon(R.drawable.ic_stop, 36)
        }
        place(bargeInBtn, 792, 400, 64, 64)
        callHangup = roundButton(R.drawable.ic_hang_up, getString(R.string.call_hangup)) { EchoMuseRuntime.hangupCall() }.apply {
            background = roundedBg(endFill, 32f)
            icon(R.drawable.ic_hang_up, 36)
        }
        place(callHangup, 880, 400, 64, 64)
        arrangeCall(picture = false)
    }

    /** The avatar is just above the state of the call. A picture takes the place of the captions and needs more room, so the avatar and the captions shrink. */
    private fun arrangeCall(picture: Boolean) {
        callPictureShown = picture
        captionScrollView.scaleX = if (picture) SMALL_CAPTIONS else 1f
        captionScrollView.scaleY = captionScrollView.scaleX
        captionScrollView.layoutParams = (if (picture) FrameLayout.LayoutParams((586 / SMALL_CAPTIONS).toInt(), (91 / SMALL_CAPTIONS).toInt()) else FrameLayout.LayoutParams(642, 392)).apply {
            // Below the card, between the state and the buttons, or from the top edge of the screen. There the last bubble ends 12 px above the buttons.
            if (picture) setMargins(206, 382, 0, 0) else setMargins(302, 0, 0, 0)
        }
        captionScrollView.isVerticalFadingEdgeEnabled = picture
        captionBubbles.low = picture
        // Some room at the top while the captions are short. Later it scrolls away with the first bubble.
        captionBubbles.setPadding(0, if (picture) 0 else 16, 0, 0)
        // Beside the captions, a long state gets two lines. The first one has the same place as a single one.
        callHeaderText.gravity = Gravity.START or if (picture) Gravity.TOP else Gravity.CENTER_VERTICAL
        callHeaderText.maxLines = if (picture) 2 else 1
        callHeaderText.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (picture) 18f else 23f)
        callHeaderText.layoutParams = (if (picture) FrameLayout.LayoutParams(BESIDE_CAPTIONS, 58) else FrameLayout.LayoutParams(445, 46)).apply {
            setMargins(15, if (picture) 390 else 386, 0, 0)
        }
        val size = if (picture) 150 else 234
        val centerX = if (picture) 107 else 147
        val centerY = if (picture) 291 else 249
        // Scaling keeps the parts of the avatar, including live video, in step. The ring is resized to keep its width.
        callBodyFrame.scaleX = size / CALL_AVATAR.toFloat()
        callBodyFrame.scaleY = callBodyFrame.scaleX
        callBodyFrame.translationX = centerX - 240f
        callBodyFrame.translationY = centerY - 240f
        val ring = size + 2 * MuseRingView.MARGIN
        callRing.layoutParams = FrameLayout.LayoutParams(ring, ring).apply {
            setMargins(centerX - ring / 2, centerY - ring / 2, 0, 0)
        }
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, getString(R.string.cd_back_to_standby)) { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    private fun settingsButtonBackground() = roundedBg(0xFF415576.toInt(), 24f, 0xFF7389A9.toInt(), 2)
    private fun settingsPanel() = FrameLayout(this).apply { background = roundedBg(0xFF253555.toInt(), 22f) }

    private fun buildSettingsList() = FrameLayout(this).apply {
        setBackgroundColor(0xFF0B1123.toInt())
        isClickable = true
        backHeading(label(getString(R.string.settings_title), DisasterPanel.TITLE.toInt(), true), BackButton(context) { settingsOverlay.visibility = View.GONE })
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 8, 18, 14)
        }
        settingsScroll = ScrollView(context).apply {
            isScrollbarFadingEnabled = false
            scrollBarSize = 6
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
            verticalScrollbarThumbDrawable = roundedBg(0xFF7389A9.toInt(), 3f)
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }
        place(settingsScroll, 0, 76, 950, 404)
        fun group(title: Int, image: Int, rows: Int = 2): FrameLayout {
            val panel = settingsPanel()
            val height = 16 + rows * SETTINGS_ROW
            panel.place(label(getString(title), 24, true).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(mint)
                icon(image, 32, mint)
                compoundDrawablePadding = 12
            }, 20, 0, 208, height)
            content.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, height).apply {
                if (content.childCount > 0) topMargin = 10
            })
            return panel
        }
        fun FrameLayout.row(title: Int, index: Int): LinearLayout {
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(getString(title), 22).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, SETTINGS_ROW, 1f))
            place(line, 240, 8 + index * SETTINGS_ROW, 652, SETTINGS_ROW)
            return line
        }
        fun LinearLayout.option(name: String, action: () -> Unit): TextView {
            val button = label(name, 19, true).apply {
                setPadding(24, 0, 24, 0)
                background = settingsButtonBackground()
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, 44).apply { marginStart = 14 })
            return button
        }
        /** A button that opens a screen of its own. It always has what is chosen there as its text. */
        fun LinearLayout.opens(action: () -> Unit) = option("", action).apply {
            minWidth = 128
            maxWidth = 416
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(24, 0, 14, 0)
            compoundDrawablePadding = 12
            setCompoundDrawables(null, null, getDrawable(R.drawable.ic_next)!!.mutate().apply { setTint(mint); setBounds(0, 0, 26, 26) }, null)
        }
        /** Puts a second, smaller line below the name of the row. */
        fun LinearLayout.explained(text: String): TextView {
            val name = getChildAt(0)
            removeView(name)
            val explanation = label(text, 15).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(0xFFDFE9FF.toInt())
                maxLines = 1
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(name, LinearLayout.LayoutParams(MATCH_PARENT, 28))
                addView(explanation, LinearLayout.LayoutParams(MATCH_PARENT, 20))
            }, LinearLayout.LayoutParams(0, SETTINGS_ROW, 1f))
            return explanation
        }
        fun LinearLayout.slider(
            description: Int, limit: Int, step: Int, released: () -> Unit = {}, action: (Int) -> Unit,
        ): Pair<SeekBar, TextView> {
            val bar = SeekBar(context).apply {
                contentDescription = getString(description)
                max = limit / step
                progressTintList = android.content.res.ColorStateList.valueOf(mint)
                thumbTintList = android.content.res.ColorStateList.valueOf(mint)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) action(progress * step)
                    }

                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) = released()
                })
            }
            addView(bar, 300, SETTINGS_ROW)
            val value = label("", 19, true).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            addView(value, 72, SETTINGS_ROW)
            return bar to value
        }
        val conversation = group(R.string.settings_group_chat, R.drawable.ic_chat, rows = 11)
        chatButton = conversation.row(R.string.settings_row_chat, 0).option("") { showChatPicker() }.apply {
            minWidth = 128
            maxWidth = 416
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val modes = conversation.row(R.string.settings_row_call_mode, 1)
        modeButtons = listOf(getString(R.string.settings_mode_voice), getString(R.string.settings_mode_video)).mapIndexed { index, name ->
            modes.option(name) {
                if (EchoMuseRuntime.state.value.videoCallEnabled != (index == 1)) EchoMuseRuntime.toggleVideoCallMode()
            }
        }
        val limits = conversation.row(R.string.settings_row_call_limit, 2)
        limitButtons = CallLimit.CHOICES.map { minutes ->
            limits.option(getString(R.string.settings_minutes, minutes)) { EchoMuseRuntime.setCallLimit(minutes) }.apply { setPadding(14, 0, 14, 0) }
        }
        conversation.row(R.string.settings_row_call_music, 3)
            .slider(R.string.settings_row_call_music, 100, 5, action = EchoMuseRuntime::setCallMusicPercent).let { (bar, value) ->
                callMusicBar = bar
                callMusicValue = value
            }
        conversation.row(R.string.settings_row_voice_boost, 4).apply {
            // The Japanese name is a little wider than the room beside the slider.
            (getChildAt(0) as TextView).apply {
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(16, 22, 1, TypedValue.COMPLEX_UNIT_PX)
            }
        }
            .slider(
                R.string.settings_row_voice_boost, EchoMuseRuntime.MAX_VOICE_BOOST, 2,
                EchoMuseRuntime::playVoiceSample, EchoMuseRuntime::setVoiceBoost,
            ).let { (bar, value) ->
                voiceBoostBar = bar
                voiceBoostValue = value
            }
        val wake = group(R.string.settings_group_wake, R.drawable.ic_wave, rows = 3)
        fun settingSwitch(description: Int, action: (Boolean) -> Unit) = android.widget.Switch(context).apply {
            contentDescription = getString(description)
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0xFF338881.toInt(), 0xFF65718B.toInt()))
            switchMinWidth = 70
            setOnClickListener { action(isChecked) }
        }
        wakeSwitch = settingSwitch(R.string.cd_wake_listening, EchoMuseRuntime::setWakeWordEnabled)
        val wakeRow = wake.row(R.string.settings_row_wake, 0)
        wakeWordButton = wakeRow.option("") { showWakeWordPicker() }.apply {
            maxWidth = 380
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        wakeRow.addView(wakeSwitch, 80, SETTINGS_ROW)
        sensitivityRow = wake.row(R.string.settings_row_sensitivity, 1)
        sensitivityNote = sensitivityRow.explained("")
        sensitivityValue = label("", 19, true).apply {
            minWidth = 128
            setPadding(24, 0, 14, 0)
            background = settingsButtonBackground()
            val chevron = getDrawable(R.drawable.ic_next)!!.mutate().apply {
                setTint(mint)
                setBounds(0, 0, 26, 26)
            }
            compoundDrawablePadding = 12
            setCompoundDrawables(null, null, chevron, null)
        }
        sensitivityRow.addView(sensitivityValue, WRAP_CONTENT, 44)
        sensitivityRow.setOnClickListener {
            if (!EchoMuseRuntime.beginWakeTuning()) {
                Toast.makeText(context, R.string.tune_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        wakePausesSwitch = settingSwitch(R.string.settings_row_wake_pauses, EchoMuseRuntime::setWakePausesForSounds)
        wake.row(R.string.settings_row_wake_pauses, 2).apply {
            explained(getString(R.string.settings_note_wake_pauses))
            addView(wakePausesSwitch, 80, SETTINGS_ROW)
        }
        holdsMicSwitch = settingSwitch(R.string.settings_row_hold_mic, EchoMuseRuntime::setHoldsMicInReply)
        conversation.row(R.string.settings_row_hold_mic, 10).apply {
            explained(getString(R.string.settings_note_hold_mic))
            addView(holdsMicSwitch, 80, SETTINGS_ROW)
        }
        val connection = group(R.string.settings_group_link, R.drawable.ic_link)
        val pairing = connection.row(R.string.settings_row_pairing, 0)
        pairStatus = label("", 16).apply {
            setTextColor(0xFFDFE9FF.toInt())
            maxWidth = 240
            maxLines = 2
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            ellipsize = TextUtils.TruncateAt.END
        }
        pairing.addView(pairStatus)
        pairing.option(getString(R.string.settings_action_repair)) {
            settingsOverlay.visibility = View.GONE
            EchoMuseRuntime.openSetupStep(2)
        }.minWidth = 166
        val token = connection.row(R.string.settings_row_token, 1)
        tokenStatus = label("", 18).apply { setTextColor(0xFFDFE9FF.toInt()) }
        token.addView(tokenStatus)
        token.option(getString(R.string.settings_action_change)) {
            settingsOverlay.visibility = View.GONE
            showTokenInputDialog()
        }.minWidth = 166
        cameraSwitch = settingSwitch(R.string.settings_row_camera) { on ->
            if (on && !MuseCamera.allowed(this@MainActivity)) {
                cameraSwitch.isChecked = false
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else EchoMuseRuntime.setCameraEnabled(on)
        }
        conversation.row(R.string.settings_row_camera, 5).addView(cameraSwitch, 80, SETTINGS_ROW)
        autoCallsSwitch = settingSwitch(R.string.settings_row_auto_calls, EchoMuseRuntime::setAutoCalls)
        remoteCameraSwitch = settingSwitch(R.string.settings_row_remote_camera, EchoMuseRuntime::setRemoteCameraEnabled)
        remoteCameraRow = conversation.row(R.string.settings_row_remote_camera, 6).apply { addView(remoteCameraSwitch, 80, SETTINGS_ROW) }
        conversation.row(R.string.settings_row_auto_calls, 7).addView(autoCallsSwitch, 80, SETTINGS_ROW)
        ongoingSoundRow = conversation.row(R.string.settings_row_ongoing_sound, 8).apply {
            // The sound of the room helps to find the level.
            roomSoundView = explained("")
            val least = RoomNoise.ONGOING_CHOICES.first
            slider(R.string.settings_row_ongoing_sound, RoomNoise.ONGOING_CHOICES.last - least, 1) {
                EchoMuseRuntime.setOngoingSoundFrom(least + it)
                showRoomSound()
            }.let { (bar, value) ->
                ongoingSoundBar = bar
                ongoingSoundValue = value
            }
        }
        quietTimeRow = conversation.row(R.string.settings_row_quiet_time, 9).apply {
            explained(getString(R.string.settings_quiet_time_help))
            val least = RoomNoise.QUIET_SECONDS.first
            slider(R.string.settings_row_quiet_time, RoomNoise.QUIET_SECONDS.last - least, RoomNoise.QUIET_STEP_SECONDS) {
                EchoMuseRuntime.setQuietSeconds(least + it)
                showRoomSound()
            }.let { (bar, value) ->
                quietTimeBar = bar
                quietTimeValue = value
            }
        }
        val display = group(R.string.settings_group_display, R.drawable.ic_sun, rows = 7)
        val transparency = display.row(R.string.settings_row_transparency, 0)
        transparency.slider(R.string.settings_row_transparency, 100, 10, action = EchoMuseRuntime::setAvatarTransparency).let { (bar, value) ->
            transparencyBar = bar
            transparencyValue = value
        }
        val avatarColors = display.row(R.string.settings_row_avatar_color, 1)
        avatarColorButtons = listOf(R.string.settings_avatar_white, R.string.settings_avatar_black).mapIndexed { index, name ->
            avatarColors.option(getString(name)) {
                if (EchoMuseRuntime.state.value.avatarBlack != (index == 1)) confirmAvatarColor(index == 1)
            }
        }
        val bubbleColors = display.row(R.string.settings_row_bubble_color, 2)
        bubbleColorButtons = BubbleColor.entries.map { color ->
            View(context).apply {
                contentDescription = getString(bubbleColorName(color))
                // The ring shows only around the selected color.
                background = LayerDrawable(arrayOf<Drawable>(
                    StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_selected), roundedBg(Color.TRANSPARENT, 22f, mint, 3))
                    },
                    InsetDrawable(roundedBg(color.argb, 16f), 6),
                ))
                setOnClickListener { EchoMuseRuntime.setBubbleColor(color) }
                bubbleColors.addView(this, LinearLayout.LayoutParams(44, 44).apply { marginStart = 14 })
            }
        }
        backgroundValue = display.row(R.string.settings_row_background, 3).opens { backgroundPicker.open() }.apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
        talkButtonSwitch = settingSwitch(R.string.settings_row_talk_button, EchoMuseRuntime::setTalkButton)
        display.row(R.string.settings_row_talk_button, 4).addView(talkButtonSwitch, 80, SETTINGS_ROW)
        val motions = display.row(R.string.settings_row_motions, 5)
        motionsNote = motions.explained("")
        motionsValue = label("", 18).apply { setTextColor(0xFFDFE9FF.toInt()) }
        motions.addView(motionsValue)
        motionsSwitch = settingSwitch(R.string.settings_row_motions) { on ->
            if (on) confirmMotions() else EchoMuseRuntime.setMotionsEnabled(false)
        }
        motions.addView(motionsSwitch, 80, SETTINGS_ROW)
        val specials = group(R.string.settings_group_special, R.drawable.ic_play, rows = specialNames.size)
        specialRows = specialNames.entries.withIndex().associate { (index, entry) ->
            val (kind, name) = entry
            val row = specials.row(name, index)
            kind to SpecialRow(row.explained(""),
                row.option("") { confirmSpecial(kind, delete = false) }.apply { minWidth = 128 },
                row.option(getString(R.string.settings_special_delete)) { confirmSpecial(kind, delete = true) }.apply { minWidth = 104 })
        }
        val autoNight = display.row(R.string.settings_row_auto_night, 6)
        autoNightSwitch = settingSwitch(R.string.settings_row_auto_night, EchoMuseRuntime::setAutoNightDim)
        autoNight.addView(autoNightSwitch, 80, SETTINGS_ROW)
        if (lightSensor() == null) {
            autoNightSwitch.isEnabled = false
            autoNight.alpha = 0.45f
        }
        val cards = group(R.string.settings_group_cards, R.drawable.ic_info, rows = 4)
        cardsSwitch = settingSwitch(R.string.settings_row_cards) { on -> EchoMuseRuntime.setCards { it.copy(enabled = on) } }
        cards.row(R.string.settings_row_cards, 0).addView(cardsSwitch, 80, SETTINGS_ROW)
        val interval = cards.row(R.string.settings_row_card_seconds, 1)
        cardSecondsButtons = CardSettings.SECONDS.map { seconds ->
            interval.option(getString(R.string.settings_card_seconds, seconds)) { EchoMuseRuntime.setCards { it.copy(seconds = seconds) } }
        }
        val kinds = cards.row(R.string.settings_row_cards_kinds, 2)
        cardKinds = kinds.opens { cardPicker.open() }
        cardRows = listOf(interval, kinds)
        cards.row(R.string.settings_row_kept_cards, 3).opens { keptCards.open() }.text = getString(R.string.settings_kept_cards_manage)
        // Without the part of the system for it, the rows for the connection are missing.
        val reaches = EchoMuseRuntime.phoneReach != null
        val notices = if (reaches) 2 else 0
        val iphone = group(R.string.settings_group_iphone, R.drawable.ic_phone, rows = notices + 5)
        phoneReachSwitch = settingSwitch(R.string.settings_row_phone_reach, EchoMuseRuntime::setPhoneReach)
        if (reaches) iphone.row(R.string.settings_row_phone_reach, 0).addView(phoneReachSwitch, 80, SETTINGS_ROW)
        phoneMusicButton = if (!reaches) null
            else iphone.row(R.string.settings_row_phone_music, 1).option("") { EchoMuseRuntime.askPhoneMusic(EchoMuseRuntime.state.value.phoneMusic != true) }
        readsIphoneSwitch = settingSwitch(R.string.settings_row_read_iphone, EchoMuseRuntime::setReadsIphone)
        iphone.row(R.string.settings_row_read_iphone, notices).apply {
            explained(getString(R.string.settings_read_iphone_help))
            addView(readsIphoneSwitch, 80, SETTINGS_ROW)
        }
        noticeVolumeRow = iphone.row(R.string.settings_row_notice_volume, notices + 1).apply {
            noticeVolumeNote = explained("")
            slider(R.string.settings_row_notice_volume, 100, 5, EchoMuseRuntime::playNoticeSample, EchoMuseRuntime::setNoticeVolume).let { (bar, value) ->
                noticeVolumeBar = bar
                noticeVolumeValue = value
            }
        }
        noticeAppsButton = iphone.row(R.string.settings_row_notice_apps, notices + 2).opens {
            noticeAppsPanel.open()
            renderSettings(EchoMuseRuntime.state.value)
        }.apply { maxWidth = 446 } // Room for two digits each.
        checksNumbersSwitch = settingSwitch(R.string.settings_row_check_numbers, EchoMuseRuntime::setChecksNumbers)
        iphone.row(R.string.settings_row_check_numbers, notices + 3).apply {
            explained(getString(R.string.settings_check_numbers_help))
            addView(checksNumbersSwitch, 80, SETTINGS_ROW)
        }
        iphone.row(R.string.settings_row_number_records, notices + 4).option(getString(R.string.settings_special_delete)) { confirmClearNumbers() }.apply { minWidth = 104 }
        iphoneGroup = iphone
        val weather = group(R.string.settings_group_weather, R.drawable.ic_cloud, rows = 7)
        weatherSwitch = settingSwitch(R.string.settings_row_weather, EchoMuseRuntime::setWeatherEnabled)
        weather.row(R.string.settings_row_weather, 0).addView(weatherSwitch, 80, SETTINGS_ROW)
        val regionRow = weather.row(R.string.settings_row_region, 1)
        regionCode = label("", 18).apply { setTextColor(0xFFDFE9FF.toInt()) }
        regionRow.addView(regionCode)
        regionValue = regionRow.opens { regionPicker.open() }.apply { maxWidth = 380 }
        axisValue = label("", 18).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        weather.row(R.string.settings_row_axis, 2).addView(axisValue)
        weather.row(R.string.settings_row_early_from, 3).slider(R.string.settings_row_early_from, EarlyWarnings.CHOICES.lastIndex, 1) {
            EchoMuseRuntime.setEarlyWarningFrom(EarlyWarnings.CHOICES[it])
        }.let { (bar, value) ->
            earlyFromBar = bar
            earlyFromValue = value
        }
        earlySoundSwitch = settingSwitch(R.string.settings_row_early_sound, EchoMuseRuntime::setEarlyWarningSound)
        weather.row(R.string.settings_row_early_sound, 4).addView(earlySoundSwitch, 80, SETTINGS_ROW)
        weather.row(R.string.settings_row_quake_from, 5).slider(R.string.settings_row_quake_from, DisasterRules.QUAKE_CHOICES.lastIndex, 1) {
            EchoMuseRuntime.setQuakeFrom(DisasterRules.QUAKE_CHOICES[it])
        }.let { (bar, value) ->
            quakeFromBar = bar
            quakeFromValue = value
        }
        weather.row(R.string.settings_row_quake_night_from, 6).slider(R.string.settings_row_quake_night_from, DisasterRules.QUAKE_CHOICES.lastIndex, 1) {
            EchoMuseRuntime.setQuakeNightFrom(DisasterRules.QUAKE_CHOICES[it])
        }.let { (bar, value) ->
            quakeNightFromBar = bar
            quakeNightFromValue = value
        }
        content.addView(label(getString(R.string.settings_weather_source), 15).apply {
            setTextColor(0xFF9FB0D0.toInt())
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 10; marginEnd = 20 })
    }

    private fun showAxis(st: EchoMuseUiState) {
        val phase = st.axis.phase
        val stopped = phase == AxisStatus.Phase.EXPIRED || phase == AxisStatus.Phase.REJECTED
        axisValue.setTextColor(if (stopped) 0xFFFFB74D.toInt() else 0xFFDFE9FF.toInt())
        axisValue.text = getString(when {
            phase == AxisStatus.Phase.OFF -> R.string.settings_axis_off
            phase == AxisStatus.Phase.EXPIRED -> R.string.settings_axis_expired
            phase == AxisStatus.Phase.REJECTED -> R.string.settings_axis_rejected
            st.weather.region == null -> R.string.settings_axis_no_region
            phase == AxisStatus.Phase.CONNECTED -> R.string.settings_axis_connected
            else -> R.string.settings_axis_connecting
        })
    }

    private fun showRoomSound() {
        val sound = EchoMuseRuntime.roomSound()
        roomSoundView.text = if (sound == null) getString(R.string.settings_room_not_heard) else getString(when {
            sound.ongoing -> R.string.settings_room_ongoing
            EchoMuseRuntime.roomQuiet() -> R.string.settings_room_quiet
            else -> R.string.settings_room_waiting
        }, sound.median)
        val st = EchoMuseRuntime.state.value
        val now = st.wakeThresholdNow(sound?.ongoing == true)
        val raised = st.wakeWordEnabled && now * 100 > st.wakeThreshold
        sensitivityNote.visibility = if (raised) View.VISIBLE else View.GONE
        if (raised) sensitivityNote.text = getString(R.string.settings_sensitivity_raised, formatThreshold((now * 100).roundToInt()))
    }

    private fun closeSettings() {
        chatDialog?.dismiss()
        settingsOverlay.visibility = View.GONE
        EchoMuseRuntime.endWakeTuning()
    }

    /**
     * Goes back to the standby screen from the settings and all that they open, [SETTINGS_REST_MS] after the last touch.
     * The time does not run during a test of the wake word, while the user can type, or under a screen of Android.
     */
    private fun leaveIdleSettings(st: EchoMuseUiState, now: Long) {
        val busy = settingsOverlay.visibility != View.VISIBLE || !resumed || st.wakeTest?.running == true ||
            chatDialog?.currentFocus is EditText
        if (settingsRest.rested(now, emptySet(), astir = busy) >= SETTINGS_REST_MS) closeSettings()
    }

    private fun openSettings() {
        backgroundPicker.visibility = View.GONE
        regionPicker.visibility = View.GONE
        noticeAppsPanel.visibility = View.GONE
        // The notifications work without the part for the contacts and messages.
        val ready = EchoMuseRuntime.iphoneData?.ready() == true
        val notices = EchoMuseRuntime.iphoneNotices?.status.let { it != null && it != IphoneNotices.Phase.IDLE } ||
            EchoMuseRuntime.state.value.noticeApps.size > 1
        iphoneGroup.visibility = if (ready || notices) View.VISIBLE else View.GONE
        cardPicker.visibility = View.GONE
        keptCards.close()
        renderSettings(EchoMuseRuntime.state.value)
        settingsScroll.scrollTo(0, 0)
        showRoomSound()
        settingsOverlay.visibility = View.VISIBLE
    }

    private inner class BackgroundPicker : FrameLayout(this@MainActivity) {
        private inner class Cell(val name: String, val thumbnail: File?, val selected: Boolean, val action: () -> Unit)

        private val root = BackgroundPictures.root()
        private var folder = root
        private var cells = emptyList<Cell>()
        private var listing: Job? = null
        private val thumbnails = LruCache<String, Bitmap>(48)
        private val decoding = Dispatchers.IO.limitedParallelism(2)
        private val title = label("", DisasterPanel.TITLE.toInt(), true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        private val note = label("", 22).apply { setTextColor(0xFFDFE9FF.toInt()) }
        private val adapter = object : BaseAdapter() {
            override fun getCount() = cells.size
            override fun getItem(position: Int) = cells[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                val view = old as? CellView ?: CellView()
                view.show(cells[position])
                return view
            }
        }
        private val grid = GridView(context).apply {
            numColumns = 4
            horizontalSpacing = 12
            verticalSpacing = 12
            clipToPadding = false
            setPadding(0, 0, 0, 16)
            adapter = this@BackgroundPicker.adapter
            setOnItemClickListener { _, _, position, _ -> cells.getOrNull(position)?.action?.invoke() }
        }

        init {
            visibility = View.GONE
            isClickable = true
            setBackgroundColor(0xFF0B1123.toInt())
            backHeading(title, BackButton(context, R.string.background_back) { back() }, 867)
            place(grid, 20, 76, 920, 404)
            place(note, 40, 260, 880, 120)
        }

        private inner class CellView : FrameLayout(this@MainActivity) {
            private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
            private val name = label("", 18, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(10, 0, 10, 0)
            }
            private var job: Job? = null

            init {
                layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, 150)
                outlineProvider = roundedOutline(18f)
                clipToOutline = true
                // The rounded corners let a little of this color through around the picture, so keep it dark.
                setBackgroundColor(0xFF253555.toInt())
                addView(picture, LayoutParams(MATCH_PARENT, 112))
                addView(name, LayoutParams(MATCH_PARENT, 38, Gravity.BOTTOM))
            }

            fun show(cell: Cell) {
                job?.cancel()
                name.text = cell.name
                name.setTextColor(if (cell.selected) ink else Color.WHITE)
                isSelected = cell.selected
                name.setBackgroundColor(if (cell.selected) mint else Color.TRANSPARENT)
                val file = cell.thumbnail
                if (file == null) {
                    picture.setImageResource(R.drawable.lake)
                    return
                }
                val key = "${file.path}|${file.lastModified()}"
                val cached = thumbnails[key]
                picture.setImageBitmap(cached)
                if (cached != null) return
                job = uiScope.launch {
                    val bitmap = withContext(decoding) { BackgroundPictures.decode(file, 224, 112) } ?: return@launch
                    thumbnails.put(key, bitmap)
                    picture.setImageBitmap(bitmap)
                }
            }
        }

        fun open() {
            val choice = EchoMuseRuntime.state.value.standbyBackground
            folder = File(root, choice.substringBeforeLast('/', "")).takeIf { it.isDirectory } ?: root
            visibility = View.VISIBLE
            if (checkSelfPermission(picturePermission) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(picturePermission), REQ_PICTURES)
            }
            refresh()
        }

        fun refresh() {
            reload()
            scanPictures(root) { runOnUiThread { if (visibility == View.VISIBLE) reload() } }
        }

        fun back() {
            if (folder == root) visibility = View.GONE else enter(folder.parentFile ?: root)
        }

        private fun enter(target: File) {
            folder = target
            reload()
            grid.setSelection(0)
        }

        private fun choose(choice: String) {
            // Load again even if the choice is the same, because the picture itself may have been replaced.
            backgroundChoice = ""
            backgroundPicture = null
            backgroundDue = 0L
            EchoMuseRuntime.setStandbyBackground(choice)
            refreshBackground(EchoMuseRuntime.state.value)
            visibility = View.GONE
        }

        private fun reload() {
            val folder = folder
            val choice = EchoMuseRuntime.state.value.standbyBackground
            title.text = if (folder == root) getString(R.string.background_title) else folder.relativeTo(root).path
            listing?.cancel()
            listing = uiScope.launch {
                val found = withContext(Dispatchers.IO) {
                    val content = BackgroundPictures.list(folder)
                    content to content.folders.map { it to BackgroundPictures.list(it) }
                }
                val (content, folders) = found
                cells = buildList {
                    if (folder == root) {
                        add(Cell(getString(R.string.background_default), null, choice.isEmpty()) { choose("") })
                    } else if (content.pictures.isNotEmpty()) {
                        val all = folder.relativeTo(root).path + "/"
                        add(Cell(getString(R.string.background_all, content.pictures.size), content.pictures[0], choice == all) {
                            choose(all)
                        })
                    }
                    folders.filter { (_, inside) -> inside.pictures.isNotEmpty() || inside.folders.isNotEmpty() }
                        .forEach { (file, inside) ->
                            val name = getString(R.string.background_folder, file.name, inside.pictures.size)
                            val selected = choice.startsWith(file.relativeTo(root).path + "/")
                            add(Cell(name, inside.pictures.firstOrNull(), selected) { enter(file) })
                        }
                    content.pictures.forEach { file ->
                        val path = file.relativeTo(root).path
                        add(Cell(file.name, file, choice == path) { choose(path) })
                    }
                }
                adapter.notifyDataSetChanged()
                note.text = when {
                    checkSelfPermission(picturePermission) != PackageManager.PERMISSION_GRANTED ->
                        getString(R.string.background_permission)
                    folder == root && cells.size == 1 -> getString(R.string.background_empty)
                    else -> ""
                }
            }
        }
    }

    private val picturePermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    // Android 11 hides files from other apps until they are indexed, which some ways of copying do not trigger.
    private fun scanPictures(folder: File, done: () -> Unit = {}) {
        MediaScannerConnection.scanFile(applicationContext, arrayOf(folder.path), null) { _, _ -> done() }
    }

    /** Loads the chosen background when it changes, and the next picture of a folder when it is due. */
    private fun refreshBackground(st: EchoMuseUiState) {
        val choice = st.standbyBackground
        val changed = choice != backgroundChoice
        if (!changed && (SystemClock.elapsedRealtime() < backgroundDue || !standbyContainer.isShown)) return
        val current = backgroundPicture.takeUnless { changed }
        backgroundChoice = choice
        backgroundDue = Long.MAX_VALUE
        backgroundJob?.cancel()
        if (choice.isEmpty()) {
            showBackground(null, null)
            return
        }
        backgroundJob = uiScope.launch {
            val found = withContext(Dispatchers.IO) {
                val file = File(BackgroundPictures.root(), choice)
                val files = if (choice.endsWith("/")) {
                    BackgroundPictures.candidates(BackgroundPictures.list(file).pictures, current)
                } else {
                    listOf(file)
                }
                // A folder with one picture comes back to the picture already on screen.
                files.firstNotNullOfOrNull { next ->
                    if (next == current) next to null
                    else BackgroundPictures.decode(next, SCENERY_WIDTH, SCENERY_HEIGHT)?.let { next to it }
                }
            }
            if (found == null) {
                showBackground(null, null)
            } else if (found.second != null) {
                showBackground(found.first, found.second)
            }
            // Index pictures copied meanwhile, so that the next change finds them.
            if (choice.endsWith("/")) scanPictures(File(BackgroundPictures.root(), choice))
            // Storage may not be ready right after boot, so a missing picture is tried again.
            backgroundDue = when {
                found == null -> SystemClock.elapsedRealtime() + BACKGROUND_RETRY_MS
                choice.endsWith("/") -> SystemClock.elapsedRealtime() + BACKGROUND_INTERVAL_MS
                else -> Long.MAX_VALUE
            }
        }
    }

    /** The cards show a little of the [scenery], blurred. */
    private fun showGlass(scenery: Drawable) {
        glassJob?.cancel()
        glassJob = uiScope.launch {
            val glass = withContext(Dispatchers.Default) { CardGlass.of(scenery) }
            standbyDeck.glass.show(glass)
            callCards.glass.show(glass)
        }
    }

    private fun showBackground(file: File?, bitmap: Bitmap?) {
        if (file == null && backgroundPicture == null && standbyPictureShade.visibility == View.GONE) return
        backgroundPicture = file
        fun image(): Drawable = bitmap?.let { BitmapDrawable(resources, it) } ?: getDrawable(R.drawable.lake)!!
        val shown = standbyScenery.drawable.let { if (it is TransitionDrawable) it.getDrawable(1) else it }
        standbyScenery.setImageDrawable(TransitionDrawable(arrayOf(shown, image())).apply { startTransition(800) })
        suspendedScenery.setImageDrawable(image())
        callScenery.setImageDrawable(image())
        showGlass(image())
        standbyPictureShade.visibility = if (file == null) View.GONE else View.VISIBLE
    }

    private inner class WakeTuning : FrameLayout(this@MainActivity) {
        private val secondary = 0xFFDFE9FF.toInt()
        private val amber = 0xFFFFCF87.toInt()
        private var levels = WakeWord.HEY_MUSE.levels
        private var draft = levels.default
        private val status = label("", 25, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val title = label("", DisasterPanel.TITLE.toInt(), true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val hint = caption()
        private val score = label("", 26, true)
        private val thresholdTitle = caption(Gravity.END)
        private val threshold = label("", 27, true)
        private val chart = WakeScoreChart(context)
        private val raw = caption(Gravity.END)
        private val current = label("", 26, true)
        private val note = caption()
        private val save = button(getString(R.string.tune_save)) { EchoMuseRuntime.endWakeTuning(draft) }
        private val test = button("") { EchoMuseRuntime.startWakeTest(draft) }
        private val low = button(getString(R.string.settings_sensitivity_low)) { changeTo(levels.low) }
        private val default = button(getString(R.string.settings_sensitivity_default)) { changeTo(levels.default) }
        private val high = button(getString(R.string.settings_sensitivity_high)) { changeTo(levels.high) }
        private val meaning = caption()
        private val decrease = button("−", 30) { changeTo((draft - levels.step).coerceAtLeast(levels.min)) }
        private val increase = button("+", 30) { changeTo((draft + levels.step).coerceAtMost(levels.max)) }

        private fun caption(align: Int = Gravity.START) = label("", 17).apply {
            gravity = align or Gravity.CENTER_VERTICAL
            setTextColor(secondary)
        }

        private fun button(title: String, size: Int = 20, action: () -> Unit) = label(title, size, true).apply {
            background = settingsButtonBackground()
            maxLines = 1
            setOnClickListener { action() }
        }

        init {
            visibility = View.GONE
            isClickable = true
            setBackgroundColor(0xFF0B1123.toInt())
            backHeading(title, BackButton(context, R.string.tune_back) { EchoMuseRuntime.endWakeTuning() })
            save.selectOption(true)
            place(save, 808, 12, 112, 52)

            val trial = settingsPanel()
            place(trial, 20, 76, 376, 236)
            trial.place(status, 20, 20, 336, 52)
            trial.place(hint, 20, 72, 336, 56)
            // Wrap the icon and translated text together, with equal space on both sides.
            test.icon(R.drawable.ic_mic, 26)
            test.setPadding(32, 0, 32, 0)
            trial.addView(test, FrameLayout.LayoutParams(WRAP_CONTENT, 58, Gravity.CENTER_HORIZONTAL).apply {
                topMargin = 149
            })

            val results = settingsPanel()
            place(results, 408, 76, 532, 236)
            results.place(caption().apply {
                text = getString(R.string.tune_score)
                setTextColor(mint)
            }, 20, 10, 94, 40)
            results.place(score, 114, 10, 100, 40)
            thresholdTitle.setTextColor(amber)
            results.place(thresholdTitle, 222, 10, 210, 40)
            results.place(threshold, 434, 10, 82, 40)
            results.place(chart, 20, 55, 492, 129)
            results.place(meaning, 20, 189, 280, 36)
            results.place(raw, 300, 189, 212, 36)

            val adjustment = settingsPanel()
            place(adjustment, 20, 324, 920, 136)
            adjustment.place(label(getString(R.string.tune_sensitivity), 22, true).apply {
                setTextColor(mint)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }, 20, 18, 116, 56)
            listOf(low, default, high).forEachIndexed { i, choice -> adjustment.place(choice, 144 + 108 * i, 20, 96, 52) }
            adjustment.place(label(getString(R.string.tune_threshold), 22, true).apply {
                setTextColor(mint)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }, 480, 18, 184, 56)
            decrease.contentDescription = getString(R.string.tune_decrease)
            increase.contentDescription = getString(R.string.tune_increase)
            adjustment.place(decrease, 684, 18, 56, 56)
            adjustment.place(current, 740, 18, 104, 56)
            adjustment.place(increase, 844, 18, 56, 56)
            adjustment.place(note, 20, 82, 880, 44)
        }

        private fun TextView.enable(enabled: Boolean) {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }

        private fun changeTo(cutoff: Int) {
            draft = cutoff
            render(EchoMuseRuntime.state.value)
        }

        fun render(st: EchoMuseUiState) {
            if (visibility != View.VISIBLE) {
                levels = st.wakeWord.levels
                draft = st.wakeThreshold
                meaning.setText(if (st.wakeWord.model == null) R.string.tune_mean else R.string.tune_step)
                visibility = View.VISIBLE
            }
            val word = st.wakeWord.name
            title.text = getString(R.string.tune_title, word)
            val trial = st.wakeTest
            val running = trial?.running == true
            val failed = trial?.failed == true
            val result = trial?.takeUnless { running || failed }
            val changed = result != null && result.threshold != draft
            val color = if (failed || result?.detected == false) amber else mint
            status.setTextColor(color)
            status.text = when {
                st.wakeTestPrepares -> getString(R.string.tune_preparing)
                running -> getString(R.string.tune_speak, word)
                failed -> getString(R.string.tune_failed)
                result == null -> getString(R.string.tune_ready)
                result.detected -> getString(R.string.tune_hit)
                else -> getString(R.string.tune_miss)
            }
            status.icon(when {
                failed || result?.detected == false -> R.drawable.ic_missed
                result?.detected == true -> R.drawable.ic_detected
                else -> R.drawable.ic_mic
            }, 32, color)
            hint.setText(when {
                failed -> R.string.tune_failed_hint
                st.wakeTestPrepares -> R.string.tune_preparing_hint
                changed -> R.string.tune_changed
                else -> R.string.tune_hint
            })
            test.setText(when {
                running -> R.string.tune_testing
                trial == null -> R.string.tune_start
                else -> R.string.tune_retry
            })
            val testedThreshold = result?.threshold ?: draft
            score.text = result?.let { String.format(Locale.ROOT, "%.4f", it.peakMean) } ?: "—"
            raw.text = getString(R.string.tune_raw, result?.let { String.format(Locale.ROOT, "%.3f", it.peakScore) } ?: "—")
            thresholdTitle.setText(if (changed) R.string.tune_previous else R.string.tune_threshold)
            threshold.text = formatThreshold(testedThreshold)
            chart.show(result?.means.orEmpty(), testedThreshold, levels.chartMax)
            current.text = formatThreshold(draft)
            for ((choice, level) in listOf(low to levels.low, default to levels.default, high to levels.high)) {
                choice.selectOption(level == draft)
                choice.enable(!running)
            }
            test.enable(!running)
            save.enable(!running)
            decrease.enable(!running && draft > levels.min)
            increase.enable(!running && draft < levels.max)
            val sensitive = draft < levels.high
            note.setTextColor(if (sensitive) amber else secondary)
            note.icon(R.drawable.ic_info, 22, if (sensitive) amber else secondary)
            note.setText(if (sensitive) R.string.tune_warning else R.string.tune_note)
        }
    }

    private fun AlertDialog.Builder.showChatDialog() {
        chatDialog = show().apply {
            // A dialog has a window of its own, so its touches do not come to the activity.
            val window = window!!
            val inner = window.callback
            window.callback = object : Window.Callback by inner {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    settingsRest.restart()
                    return inner.dispatchTouchEvent(event)
                }
            }
            getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(mint)
            getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Color.WHITE)
            getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(mint)
            setOnDismissListener { if (chatDialog === it) chatDialog = null }
        }
    }

    private fun bubbleColorName(color: BubbleColor) = when (color) {
        BubbleColor.BROWN -> R.string.bubble_color_brown
        BubbleColor.BLUE -> R.string.bubble_color_blue
        BubbleColor.GREEN -> R.string.bubble_color_green
        BubbleColor.PURPLE -> R.string.bubble_color_purple
        BubbleColor.PINK -> R.string.bubble_color_pink
    }

    private fun confirmAvatarColor(black: Boolean) {
        val color = getString(if (black) R.string.settings_avatar_black else R.string.settings_avatar_white)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.settings_row_avatar_color))
            .setMessage(getString(R.string.dialog_avatar_color_body, color, MotionSet.INITIAL))
            .setPositiveButton(getString(R.string.dialog_avatar_color_change)) { _, _ -> EchoMuseRuntime.setAvatarBlack(black) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun confirmClearNoticeApps() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.notice_apps_clear))
            .setMessage(getString(R.string.dialog_notice_apps_body))
            .setPositiveButton(getString(R.string.notice_apps_clear)) { _, _ -> EchoMuseRuntime.clearNoticeApps() }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun confirmClearNumbers() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.settings_row_number_records))
            .setMessage(getString(R.string.dialog_number_records_body))
            .setPositiveButton(getString(R.string.settings_special_delete)) { _, _ -> EchoMuseRuntime.clearNumberRecords() }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun confirmDeleteCard(entry: SlideEntry, delete: () -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_kept_card_title))
            .setMessage(getString(R.string.dialog_kept_card_body, entry.title))
            .setPositiveButton(getString(R.string.settings_special_delete)) { _, _ -> delete() }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun confirmMotions() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.settings_row_motions))
            .setMessage(getString(R.string.dialog_motions_body, MotionSet.INITIAL, MotionSet.MAX))
            .setPositiveButton(getString(R.string.dialog_motions_start)) { _, _ -> EchoMuseRuntime.setMotionsEnabled(true) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            // The switch has moved already. Put it back if the user does not agree.
            .setOnCancelListener { renderSettings(EchoMuseRuntime.state.value) }
            .showChatDialog()
        chatDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener { chatDialog?.cancel() }
    }

    private fun showChatPicker() {
        val state = EchoMuseRuntime.state.value
        val chats = state.chats ?: return
        val keys = listOf(ChatTargets.MAIN) + chats.threads.keys
        val mainLabel = getString(R.string.chat_main)
        val labels = (listOf(mainLabel) + chats.threads.keys.map {
            if (it == mainLabel) "$it (${getString(R.string.chat_side_label)})" else it
        }).toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_chat_picker_title))
            .setSingleChoiceItems(labels, keys.indexOf(chats.selected)) { dialog, index ->
                dialog.dismiss()
                applyChat(state.pairedOwnerKey, keys[index])
            }
            .setNeutralButton(getString(R.string.dialog_chat_new_button)) { _, _ -> showNewChat(state.pairedOwnerKey) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun showWakeWordPicker() {
        val state = EchoMuseRuntime.state.value
        val words = state.wakeWords
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.settings_group_wake))
            .setSingleChoiceItems(words.map { it.name }.toTypedArray(), words.indexOf(state.wakeWord)) { dialog, index ->
                dialog.dismiss()
                EchoMuseRuntime.selectWakeWord(words[index].id)
            }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun showNewChat(owner: String) {
        val input = EditText(this).apply {
            hint = getString(R.string.dialog_new_chat_hint)
            setSingleLine()
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_new_chat_title))
            .setMessage(getString(R.string.dialog_new_chat_message, getString(R.string.chat_first_message)))
            .setView(FrameLayout(this).apply {
                setPadding(24, 8, 24, 0)
                addView(input, MATCH_PARENT, WRAP_CONTENT)
            })
            .setPositiveButton(getString(R.string.dialog_new_chat_confirm)) { _, _ -> applyChat(owner, input.text.toString(), ChatAction.CREATE_AND_SELECT) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun applyChat(owner: String, name: String, action: ChatAction = ChatAction.SELECT) {
        uiScope.launch {
            try {
                EchoMuseRuntime.changeChat(owner, name, action)
            } catch (e: CommandFailure) {
                Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = getString(R.string.dialog_token_counter_initial)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = getString(
                        if (ok) R.string.dialog_token_counter_valid else R.string.dialog_token_counter_progress,
                        str.length,
                    )
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_token_title))
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_save)) { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    val errMsg = when (val ex = res.exceptionOrNull()) {
                        is IllegalArgumentException, null -> getString(R.string.dialog_token_error_fallback)
                        else -> ex.message ?: getString(R.string.dialog_token_error_fallback)
                    }
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(getString(R.string.dialog_token_error_title))
                        .setMessage(errMsg)
                        .setPositiveButton(getString(R.string.dialog_retry_input)) { _, _ -> showTokenInputDialog() }
                        .setNegativeButton(getString(R.string.dialog_cancel), null)
                        .show()
                }
            }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .show()
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = DateTimeFormatter.ofPattern(getString(R.string.standby_date_pattern), Locale.getDefault()).format(now)
        if (clockTextView.text.toString() != timeText) {
            clockTextView.text = colon.mark(timeText)
            callClock.text = colon.mark(timeText)
            if (::weatherCard.isInitialized) weatherCard.refresh()
            if (::standbyDeck.isInitialized) standbyDeck.refresh()
        }
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
            callDate.text = dateText
        }
    }

    /** The colon follows the wall clock. Each wait is measured from it again, so that it neither drifts nor keeps a wrong state after the time is set. */
    private fun blinkColon() {
        blinkJob?.cancel()
        blinkJob = uiScope.launch {
            var phase = ClockBlink.at(System.currentTimeMillis())
            while (isActive) {
                showColon(phase.on)
                delay(phase.nextMs)
                phase = ClockBlink.after(phase.on, System.currentTimeMillis())
            }
        }
    }

    private fun showColon(on: Boolean) {
        if (colon.on == on) return
        colon.on = on
        staleClocks += listOf(clockTextView, callClock)
        redrawColon()
    }

    /** Only a clock that can be seen is drawn again. The others wait for the frame in which they come into view. */
    private fun redrawColon() {
        staleClocks.removeAll { clock -> seen(clock).also { if (it) clock.invalidate() } }
    }

    /** The settings, the black screen at the start and an early warning cover the whole screen. */
    private fun seen(clock: View) = started && clock.isShown && settingsOverlay.visibility != View.VISIBLE && startCover == null &&
        earlyWarningView.visibility != View.VISIBLE

    /** Lets new captions scroll into view again. */
    private fun followCaptions() {
        lastAutoScrollResetJob?.cancel()
        userScrolledUp = false
        captionScrollView.isVerticalScrollBarEnabled = false
        jumpLatestBtn.visibility = View.GONE
        captionBubbles.room = if (callPictureShown) captionScrollView.layoutParams.height - captionScrollView.paddingBottom else null
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            followCaptions()
            captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private var lastAppliedDimBrightness: Boolean? = null
    private var lastRenderedStage: ScreenStage? = null

    private fun renderState(st: EchoMuseUiState) {
        liftStartCover(st)
        val stage = st.effectiveStage
        // A call that comes in is not hidden by the settings. The user can still open them during it.
        if (stage != ScreenStage.STANDBY || !st.isPaired || st.phone != null && !phoneOn) {
            closeSettings()
        }
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                followCaptions()
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        earlyWarningView.show(st.earlyWarning)
        // The volume keys change how loud the caller is.
        volumeControlStream = if (st.phone != null) AudioManager.STREAM_VOICE_CALL else AudioManager.USE_DEFAULT_STREAM_TYPE
        // Disaster information without a call must not light up a dark room. The camera has to be noticed.
        val applyLowBrightness = st.nightDimEnabled && !(st.cardArrived && st.cardAtNight) && st.earlyWarning == null && st.callCamera == null && !st.phoneCard && (st.iphoneNotice?.ringing != true || st.settingsOpen) && (stage != ScreenStage.CALL || st.callPhase == CallPhase.IDLE)
        dimScrimView.visibility = if (applyLowBrightness) View.VISIBLE else View.GONE
        if (lastAppliedDimBrightness != applyLowBrightness) {
            lastAppliedDimBrightness = applyLowBrightness
            val lp = window.attributes
            lp.screenBrightness = if (applyLowBrightness) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }

        val showSuspended = stage == ScreenStage.STANDBY && st.suspendedVmId != null && !st.phoneCard
        // After a call, the standby screen is there at once. Only what the user can watch changes step by step.
        val watched = standbyContainer.isShown
        suspendedPanel.visibility = if (showSuspended) View.VISIBLE else View.GONE
        standbyContainer.visibility = if (stage == ScreenStage.STANDBY && !showSuspended) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        if (stage != ScreenStage.STANDBY || showSuspended) {
            walk.stop()
            standbyChange.settle()
        }
        // Live H.264 and avatar clips share the hardware decoder, so release the clip first. Only the short clip for the camera runs beside it.
        if (stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.videoCallEnabled && !actsIn(clip, st))) releaseClip()
        ensureStillBitmapLoaded(st.avatarAssets, avatarTransparency(st) > 0)

        // Only the one that can be seen counts how long it is left alone.
        standbyDeck.showDial(st.dial.takeIf { stage == ScreenStage.STANDBY }, watched)
        callCards.showDial(st.dial.takeIf { stage == ScreenStage.CALL })
        when (stage) {
            ScreenStage.STANDBY -> if (!showSuspended) renderStandby(st, watched) else releaseClip()
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        musicLevel.listen(resumed && standbyContainer.visibility == View.VISIBLE && standbyRing.music)
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
        phoneShown = st.phoneCard
        phoneOn = st.phoneOn
    }

    /** One line, or two smaller ones for a long name. Only a name that needs more than those is cut. */
    private fun fitTalk(name: String): String {
        val text = getString(R.string.standby_action_talk, name)
        val room = if (besideCard) TALK_ROOM_BESIDE_CARD else TALK_ROOM
        if (talk.paint.measureText(text) <= room) return text
        talk.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (besideCard) 15f else 20f)
        val paint = talk.paint
        val before = text.substringBefore(name).trim()
        val after = text.substringAfterLast(name).trim()
        if (paint.measureText(name) <= room) return listOf(before, name, after).filter { it.isNotEmpty() }.joinToString("\n")
        val words = listOf(before, name).filter { it.isNotEmpty() }.joinToString(" ")
        val fits = paint.breakText(words, true, room, null)
        val cut = words.lastIndexOf(' ', fits).takeIf { it > before.length } ?: fits
        val end = if (after.isEmpty()) "" else " $after"
        val rest = TextUtils.ellipsize(words.substring(cut).trim(), paint, room - paint.measureText(end), TextUtils.TruncateAt.END)
        return "${words.substring(0, cut).trim()}\n$rest$end"
    }

    /** Shows the [card] that a finger brings from the [side], see [StandbyChange.hold]. Returns false if the screen cannot change now. */
    private fun bringCard(card: Drawable, side: Int): Boolean {
        val st = EchoMuseRuntime.state.value
        if (!canBring(st) || !resumed || !standbyContainer.isShown || !standbyContainer.isLaidOut || settingsOverlay.visibility == View.VISIBLE) return false
        brought = card to side
        renderState(st)
        // Nothing follows the finger, so the card must not stay.
        return standbyChange.holding.also { if (!it) cardBrought(false) }
    }

    private fun canBring(st: EchoMuseUiState) = st.effectiveStage == ScreenStage.STANDBY && st.standbyCard == null && StandbyDeck.shown(st) && st.openNotice == null && !st.phoneCard

    /** [arrived] is null if something else has ended the movement. */
    private fun cardBrought(arrived: Boolean?) {
        brought = null
        fun render() {
            wentBack = arrived != true
            renderState(EchoMuseRuntime.state.value)
        }
        // The state can have changed again meanwhile. Whatever has interrupted it may still be at work, and a render that is running then ends with wentBack false.
        if (arrived == null) standbyContainer.post(::render) else render()
    }

    private fun renderStandby(st: EchoMuseUiState, watched: Boolean) {
        // Something else has come, and takes the same place.
        if (brought != null && !canBring(st)) {
            brought = null
            standbyChange.release(true)
        }
        val card = st.standbyCard?.takeIf { StandbyDeck.visible(st) } ?: brought?.first
        val beside = card != null || st.openNotice != null || st.phoneCard
        val turns = besideCard != beside
        val quick = clockTouched || noticeWasOpen != (st.openNotice != null)
        noticeWasOpen = st.openNotice != null
        val muted = st.hardwareMicMuted
        val silenced = muted && st.errorSeverity == ErrorSeverity.NONE
        val onPhone = st.phone != null
        val blocked = silenced || onPhone
        // Without the button, the same place still tells what the user has to do.
        val hidden = !st.talkButton && !silenced && st.errorSeverity == ErrorSeverity.NONE
        // A call has the card on the right, and one that stays after it must not jump.
        if (card != null && !watched) walk.home()
        if (turns) {
            clockTouched = false
            // A call comes and goes at once.
            if (!(wentBack && besideCard) && st.phoneCard == phoneShown && resumed && watched && standbyContainer.isLaidOut && settingsOverlay.visibility != View.VISIBLE) standbyChange.picture(besideCard)
            else standbyChange.settle()
            besideCard = beside
            talkHidden = hidden
            arrangeStandby(besideCard)
            standbyBesideCard.forEach { it.visibility = if (besideCard) View.VISIBLE else View.GONE }
            standbyWithoutCard.forEach { it.visibility = if (besideCard) View.GONE else View.VISIBLE }
        }
        if (talkHidden != hidden) {
            standbyChange.settle()
            talkHidden = hidden
            placePortrait(besideCard)
        }
        standbyDeck.show(card, fade = watched)
        standbyDeck.showPhone(st.phone, st.phoneEnded, st.caller, st.phonePhoto)
        val label = when (val selected = st.chats?.selected) {
            ChatTargets.MAIN -> getString(R.string.app_name)
            null -> getString(R.string.standby_chat_load_error)
            else -> selected
        }
        if (chatLabel.text != label) chatLabel.text = label
        standbyPrimaryCard.isEnabled = !blocked
        talk.isEnabled = !blocked
        // It keeps its size for the change to a card.
        talk.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        val action = if (onPhone) getString(R.string.standby_on_phone) else when (st.errorSeverity) {
            ErrorSeverity.AUTH_REQUIRED -> getString(R.string.standby_action_repair)
            ErrorSeverity.NETWORK_WARNING -> getString(R.string.standby_action_reconnect)
            else -> if (blocked) getString(R.string.standby_action_unmute_top) else getString(R.string.standby_action_talk, st.museName)
        }
        if (talk.tag != action to besideCard) {
            // On its way, the button would keep the shape for its old text.
            if (!turns) standbyChange.settle()
            talk.tag = action to besideCard
            standbyPrimaryCard.contentDescription = action
            val plain = blocked || st.errorSeverity != ErrorSeverity.NONE
            talk.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (besideCard) (if (plain) 16f else 18f) else if (blocked) 20f else 24f)
            talk.text = if (plain) action else fitTalk(st.museName)
            // Two lines are closer to each other than to the edge of the button.
            val rows = talk.text.contains('\n')
            talk.isFallbackLineSpacing = !rows
            talk.setLineSpacing(0f, 1f)
            if (rows) talk.lineHeight = (talk.textSize * 1.25f).roundToInt()
            // Android puts the icon at the edge, so the padding brings it next to the centered text.
            val inset = if (plain) 12 else (((if (besideCard) 178 - 30 else 272 - 40) - talk.text.lines().maxOf(talk.paint::measureText)) / 2).toInt().coerceAtLeast(if (besideCard) 6 else 12)
            // The microphone fills only the middle of its icon, which would make everything look too far to the right.
            val shift = if (plain) 0 else ((if (besideCard) 24 else 30) * MIC_BLANK / 2 - 0.5f).roundToInt()
            talk.setPadding(inset - shift, if (rows) 3 else 0, inset + shift, 0)
            talk.background = roundedBg(if (blocked) 0xE64A5270.toInt() else talkFill, 30f)
            if (plain) talk.setCompoundDrawables(null, null, null, null)
            else talk.icon(R.drawable.ic_mic, if (besideCard) 24 else 30)
            if (besideCard) talk.compoundDrawablePadding = 6
        }
        if (micState.tag != muted) {
            micState.tag = muted
            micState.contentDescription = if (muted) getString(R.string.cd_mic_off) else getString(R.string.cd_mic_on)
            micState.icon(if (muted) R.drawable.ic_muted else R.drawable.ic_mic, 25,
                if (muted) 0xFFFF949A.toInt() else mint)
            micState.compoundDrawablePadding = 0
            cardMic.contentDescription = micState.contentDescription
            cardMic.icon(if (muted) R.drawable.ic_muted else R.drawable.ic_mic, 30,
                if (muted) 0xFFFF949A.toInt() else mint)
        }
        val starts = st.startsCallNow
        if (standbyAutoCallBtn.tag != st.autoCalls to starts) {
            standbyAutoCallBtn.tag = st.autoCalls to starts
            // The color of the microphone while a new notice would start a call, gray while something prevents that,
            // and yellow rather than the red of the muted microphone when it is turned off.
            for (button in listOf(standbyAutoCallBtn, cardAutoCallBtn)) {
                if (st.autoCalls) button.icon(R.drawable.ic_auto_call, 26, if (starts) mint else RESTING)
                else button.icon(R.drawable.ic_auto_call_off, 26, 0xFFFFCF87.toInt())
            }
            fun circle(radius: Float) = if (st.autoCalls) roundedBg(0x12FFFFFF, radius, 0x2BFFFFFF, 1) else roundedBg(0x22FFCF87, radius, 0x99FFCF87.toInt(), 1)
            standbyAutoCallBtn.background = circle(27f)
            cardAutoCallBtn.background = InsetDrawable(circle(CARD_AUTO_CALL / 2f), (54 - CARD_AUTO_CALL) / 2)
            // The background brought its own.
            cardAutoCallBtn.setPadding(14, 0, 14, 0)
            standbyAutoCallBtn.contentDescription = getString(when {
                !st.autoCalls -> R.string.cd_auto_calls_off
                starts -> R.string.cd_auto_calls_on
                else -> R.string.cd_auto_calls_waiting
            })
            cardAutoCallBtn.contentDescription = standbyAutoCallBtn.contentDescription
        }
        if (standbyNightBtn.tag != st.nightDimEnabled) {
            standbyNightBtn.tag = st.nightDimEnabled
            standbyNightBtn.icon(if (st.nightDimEnabled) R.drawable.ic_sun else R.drawable.ic_moon, 26)
            standbyNightBtn.contentDescription = if (st.nightDimEnabled) getString(R.string.cd_normal_brightness) else getString(R.string.cd_night_mode)
        }
        weatherCard.show(st.weather, wide = st.music == null)
        musicCard.show(st.music.takeIf { !besideCard }, wide = !st.weather.enabled)
        showNotice(st, watched)
        val note = noteLines(st.pinnedNotice).ifEmpty { if (!st.linkConnected) st.linkStatusText else "" }
        pinnedNoticeView.text = note
        standbyDeck.showRow(note, st.music.takeIf { besideCard }, st.weather)
        // It keeps its content, which is there again as soon as the avatar wakes up or the night mode ends.
        if (!besideCard) standbyLower.visibility = if (st.showsLowerRow(shownKind(st))) View.VISIBLE else View.INVISIBLE
        wentBack = false
        val side = brought?.second
        if (turns && side != null) {
            val left = (StandbyMotion.CARD + standbyDeck.translationX).roundToInt()
            val room = CallPictureView.ROOM
            standbyChange.hold(Rect(left - room, 0, left + StandbyDeckView.WIDTH + room, 480), side, ::cardBrought)
        } else if (turns) standbyChange.start(besideCard, st.nightDimEnabled, quick)
        val hasAvatar = st.errorSeverity == ErrorSeverity.NONE && st.avatarAssets.hasAnyMedia
        standbyRing.showProblem(st.errorSeverity)
        standbyPrimaryTitle.visibility = if (hasAvatar) View.GONE else View.VISIBLE
        // Messages use dark text, so they keep the white circle.
        val opacity = if (hasAvatar) 1f - avatarTransparency(st) / 100f else 1f
        (standbyPrimaryCard.background as GradientDrawable).setColor(if (hasAvatar && st.avatarBlack) Color.BLACK else Color.WHITE)
        standbyPrimaryCard.background.alpha = (255 * opacity).roundToInt()
        if (hasAvatar) {
            val shown = phoneMotion(st) ?: motion?.takeIf { it in st.standbyMotions && it.file.isFile }
            val file = shown?.file ?: st.avatarAssets.idleClip
            showClip(standbyAvatarVideo, file, st, standbyAvatarVideoTop, fade = true)
            // The official picture shows the avatar as in calls, so it does not stand in for another clip.
            val picture = poster?.takeIf { it.file == file && it.keyed == avatarTransparency(st) > 0 }?.picture
                ?: loadedStillBitmap?.takeIf { shown == null }
            if (picture != null && standbyWaits()) {
                standbyAvatarImage.setImageBitmap(picture)
                standbyAvatarImage.visibility = View.VISIBLE
            } else {
                standbyAvatarImage.visibility = View.GONE
            }
            standbyPrimaryCard.setOnClickListener {
                EchoMuseRuntime.startVoiceCall()
            }
            standbyPrimaryCard.setOnLongClickListener(null)
        } else {
            releaseClip()
            standbyAvatarVideo.visibility = View.GONE
            standbyAvatarVideoTop.visibility = View.GONE
            standbyAvatarImage.visibility = View.GONE
            standbyPrimaryTitle.text = st.errorMessage.ifEmpty { st.museName } +
                if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) getString(R.string.standby_long_press_wifi) else ""
            standbyPrimaryCard.setOnClickListener {
                when (st.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            standbyPrimaryCard.setOnLongClickListener(null)
            if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) {
                standbyPrimaryCard.setOnLongClickListener {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
    }

    /** The clip for a call of the iPhone. The user may also talk on the iPhone itself. */
    private fun phoneMotion(st: EchoMuseUiState): Motion? {
        val kind = when (st.phone?.stage) {
            null -> {
                failedPhone = null
                return null
            }
            PhoneCall.Stage.RINGING -> Motion.Kind.RINGING
            PhoneCall.Stage.DIALING, PhoneCall.Stage.ACTIVE -> Motion.Kind.ON_PHONE
        }
        return st.specialMotions.find { it.kind == kind && it.file != failedPhone && it.file.isFile }
    }

    /** A translucent card takes the place of the lower row, which would show through. */
    private fun coverLowerRow(covered: Boolean) {
        for (view in listOf(weatherCard, weatherCard.credit, musicCard)) view.alpha = if (covered) 0f else 1f
        standbyDeck.coverRow(covered)
    }

    private fun showNotice(st: EchoMuseUiState, watched: Boolean) {
        val notices = st.standbyNotices
        noticeDetail.show(st.museName, st.openNotice, notices, fade = watched)
        val waiting = notices.firstOrNull()
        // While the user reads one, the others wait as well. The user has just asked for the talk, so they also wait behind it.
        val iphone = st.iphoneNotice.takeIf { st.noCall }
        iphoneCard.show(iphone, st.appIcons)
        standbyDeck.showIphone(iphone, st.appIcons)
        // They come back when the time of the one from the iPhone is over.
        val talk = st.talk.takeIf { iphone == null }
        val notice = waiting.takeIf { st.openNotice == null && st.talk == null && iphone == null }
        noticeCard.show(st.museName, notice, notices.size - 1)
        standbyDeck.showNotice(st.museName, notice, notices.size - 1)
        val behindTalk = if (st.openNotice == null) notices.size else 0
        talkCard.show(st.museName, talk, behindTalk, st.hardwareMicMuted)
        standbyDeck.showTalk(st.museName, talk, behindTalk, st.hardwareMicMuted)
        coverLowerRow(notice != null || talk != null || iphone != null)
        // A connection problem has a ring of its own.
        val ring = waiting != null && st.errorSeverity == ErrorSeverity.NONE
        noticeRing.visibility = if (ring) View.VISIBLE else View.GONE
        noticeRing.showNotice(ring, quiet = st.sleepsAtNight(shownKind(st)))
        standbyRing.showMusic(waiting == null && st.errorSeverity == ErrorSeverity.NONE && st.music?.playing == true)
        standbyRims.forEach { it.visibility = if (ring) View.INVISIBLE else View.VISIBLE }
    }

    /** Null for the official clip. */
    private fun shownKind(st: EchoMuseUiState) = motion?.takeIf { it in st.standbyMotions }?.kind

    private fun closeNotice() {
        val notice = EchoMuseRuntime.state.value.standbyNotices.firstOrNull() ?: return
        EchoMuseRuntime.closeNotice(notice.id)
    }

    /**
     * Picks another standby clip at random. Music has clips of its own. After a while
     * without a call, a touch or news, the avatar falls asleep. In night mode, a notice of Muse is no news. It stays awake while music plays,
     * a sound goes on in the room, or a card of news, a warning or a notification of the iPhone is on the screen, and the time starts again at the end of it.
     */
    private fun changeMotion(st: EchoMuseUiState) {
        val now = SystemClock.elapsedRealtime()
        if (!resumed || !standbyContainer.isShown) {
            rest.restart()
            orderUntil = 0L
            chooseReturn(st, now)
            return
        }
        val rested = rest.rested(now, st.stirringNotices, quiet = st.quietNotices,
            astir = st.music?.playing == true || EchoMuseRuntime.soundGoesOn || st.showsNews || st.iphoneStirs || st.phoneCard)
        if (st.music?.playing == true) musicAt = now
        val kind = Motion.wanted(
            st.standbyMotions, playing = now - musicAt < MUSIC_GAP_MS, paused = st.music != null,
            rested = rested >= SLEEP_AFTER_MS,
        )
        val order = st.orderedMotion?.takeIf { it != shownOrder && it in st.standbyMotions }
        if (order != null) {
            shownOrder = order
            orderUntil = now + MOTION_INTERVAL_MS
            nextMotionAt = orderUntil
            motion = order
            return renderState(st)
        }
        if (now < orderUntil) return
        // A change of the kind does not wait for the next turn.
        if (now < nextMotionAt && kind == (motion?.kind ?: Motion.Kind.AWAKE)) return
        nextMotionAt = now + MOTION_INTERVAL_MS
        val next = Motion.next(st.standbyMotions, motion, kind)
        if (next == motion) return
        motion = next
        renderState(st)
    }

    /** Chooses the clip for the return to the standby screen, so that it does not have to change right after it. */
    private fun chooseReturn(st: EchoMuseUiState, now: Long) {
        if (st.music?.playing == true) musicAt = now
        val kind = Motion.wanted(st.standbyMotions, playing = now - musicAt < MUSIC_GAP_MS, paused = st.music != null, rested = false)
        // The official clip is the one of the calls, so another one is better here.
        if (motion?.kind != kind || motion !in st.standbyMotions) motion = Motion.next(st.standbyMotions, null, kind)
        nextMotionAt = now + MOTION_INTERVAL_MS
        val file = motion?.file ?: return
        val keyed = avatarTransparency(st) > 0
        if (posterJob?.isActive == true || poster?.let { it.file == file && it.keyed == keyed } == true) return
        posterJob = uiScope.launch {
            val picture = withContext(Dispatchers.IO) { firstFrame(file)?.let { if (keyed) removeWhite(it) else it } }
            // Without a picture, the circle stays empty until the clip plays.
            poster = Poster(file, keyed, picture)
            if (standbyContainer.isShown) renderState(EchoMuseRuntime.state.value)
        }
    }

    private class Poster(val file: File, val keyed: Boolean, val picture: Bitmap?)

    private fun firstFrame(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.getFrameAtTime(0)
        } catch (_: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun renderCall(st: EchoMuseUiState) {
        // The scenery stays where the standby screen left it.
        callScenery.translationX = standbyScenery.translationX
        callCards.glass.move(StandbyMotion.CARD, StandbyMotion.SCENERY + callScenery.translationX)
        callMode.text = when {
            st.callPhase == CallPhase.IDLE -> ""
            !st.videoCallEnabled -> getString(R.string.call_mode_voice)
            else -> getString(R.string.call_mode_video)
        }
        callTimer.show(st.callTalkSince, st.thisCallLimitMs)
        // Gray, as while a call is being connected.
        callRing.showCall(if (st.remoteCamera) CallPhase.CONNECTING else st.callPhase, st.hangupSeconds, st.listensMuted)
        // There is no call to end. A tap on the live picture stops the camera.
        callHangup.visibility = if (st.remoteCamera) View.GONE else View.VISIBLE
        val countdown = st.callPhase == CallPhase.LISTENING && st.hangupSeconds > 0
        callHeaderText.setTextColor(MuseRingView.textColor(st.callPhase, countdown, st.listensMuted))
        val state = when (st.callPhase) {
            CallPhase.CONNECTING -> getString(R.string.call_phase_connecting)
            CallPhase.WAKING_VM -> getString(R.string.call_phase_waking)
            CallPhase.LISTENING -> when {
                st.listensMuted -> if (countdown) getString(R.string.call_phase_muted_countdown, st.hangupSeconds) else getString(R.string.call_phase_muted)
                countdown -> getString(R.string.call_phase_countdown, st.hangupSeconds)
                else -> getString(R.string.call_phase_listening)
            }
            CallPhase.THINKING -> if (st.callPreparing) getString(R.string.call_phase_preparing)
                else workLine(st.workText, getString(R.string.call_work_responding)) ?: getString(R.string.call_phase_thinking)
            CallPhase.SPEAKING -> getString(R.string.call_phase_speaking, st.museName)
            CallPhase.IDLE -> if (st.remoteCamera) getString(R.string.camera_remote) else ""
        }
        val live = st.videoCallEnabled && st.liveVideoActive
        val transparency = avatarTransparency(st)
        callVideoBackdrop.setBackgroundColor(if (st.avatarBlack) Color.BLACK else Color.WHITE)
        callVideoBackdrop.alpha = 1f - transparency / 100f
        val liveTexture = callLiveVideoView.surfaceTexture
        if (st.videoCallEnabled && liveTexture != null && liveKeyed != transparency > 0) {
            bindLiveVideo(liveTexture, callLiveVideoView.width, callLiveVideoView.height, transparency > 0)
        }
        callLiveVideoView.visibility = if (st.videoCallEnabled) View.VISIBLE else View.GONE
        // TextureView only creates its surface while VISIBLE, so alpha hides it, with any previous frame, until live video starts.
        val acting = actsIn(clip, st) && clip?.drawn == true
        callLiveVideoView.alpha = if (live && !acting) 1f else 0f
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val act = st.cameraAct?.takeIf { it.id != failedAct && resumed }
        val file = act?.clip?.file ?: if (st.videoCallEnabled) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip
            // The fade takes time, so it starts before the reply is heard.
            CallPhase.THINKING -> if (st.replyQueued) assets.idleClip else assets.workingClip
            else -> assets.idleClip
        }
        val fadeable = listOf(assets.idleClip, assets.workingClip) + st.specialMotions.map { it.file }
        showClip(callAvatarVideo, file, st, callAvatarVideoTop, fade = file in fadeable && clip?.file in fadeable)
        if (act != null) clip?.takeIf { it.file == file }?.let { followAct(it, act) }
        val still = !live && loadedStillBitmap != null &&
            !covered(callAvatarVideo, file) && !covered(callAvatarVideoTop, file)
        if (still) callAvatarImage.setImageBitmap(loadedStillBitmap)
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && file == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        val transcript = st.transcriptText.ifBlank {
            if (st.callPhase == CallPhase.LISTENING) getString(R.string.call_prompt_speak) else ""
        }
        // The words of the reply can come before its sound, while the call still shows the work.
        val thinking = st.callPhase == CallPhase.THINKING && !st.replyQueued
        if (thinking != lastRenderedThinking || transcript != lastRenderedTranscript || st.transcriptUserParts != lastRenderedUserParts ||
            st.transcriptReactions != lastRenderedReactions || st.transcriptWaiting != lastRenderedWaiting || st.bubbleColor != lastRenderedBubbleColor) {
            lastRenderedThinking = thinking
            lastRenderedTranscript = transcript
            lastRenderedUserParts = st.transcriptUserParts
            lastRenderedReactions = st.transcriptReactions
            lastRenderedWaiting = st.transcriptWaiting
            lastRenderedBubbleColor = st.bubbleColor
            val messages = if (st.transcriptText.isNotBlank()) captionMessages(transcript, st.transcriptUserParts, st.transcriptReactions, st.transcriptWaiting)
                else if (transcript.isEmpty()) emptyList() else listOf(CaptionMessage(transcript, user = false, plain = true))
            captionBubbles.show(messages, st.bubbleColor.argb, thinking)
            if (!userScrolledUp) captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
        showCallPicture(st.callPicture ?: st.alertPanel, st.callCamera.takeIf { resumed }, st.dial != null)
        callHeaderText.text = if (callPictureShown) wrapWords(state, BESIDE_CAPTIONS.toFloat(), callHeaderText.paint::measureText) else state
        bargeInBtn.visibility = if (st.canInterrupt) View.VISIBLE else View.GONE
    }

    /** The live picture of the camera takes the same place, and comes before any other picture. */
    private fun showCallPicture(picture: Drawable?, shot: CameraShot?, dials: Boolean) {
        callCameraView.show(shot)
        callCards.show(picture, hidden = shot != null)
        val covered = picture != null || shot != null || dials
        if (covered == callPictureShown) return
        arrangeCall(covered)
        followCaptions()
        captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = getString(R.string.setup_step1_header)
                setupTitle.text = getString(R.string.setup_step1_title)
                setupStatus.text = if (st.hasSdkToken) {
                    getString(R.string.setup_step1_registered, st.sdkTokenMasked, st.sdkTokenFingerprint)
                } else {
                    getString(R.string.setup_step1_prompt)
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = getString(R.string.setup_step1_next)
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = getString(R.string.settings_action_change)
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = getString(R.string.setup_step1_enter_on_screen)
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = getString(R.string.setup_step1_help_title)
                setupHelp.text = getString(R.string.setup_step1_help_body)
            }
            2 -> {
                setupStepHeader.text = getString(R.string.setup_step2_header)
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = getString(R.string.setup_step2_open_status, mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = getString(R.string.setup_step2_stop)

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty {
                        if (st.needsPairingRepair) getString(R.string.setup_step2_repair_notice)
                        else getString(R.string.setup_step2_idle_notice)
                    }
                    setupPrimaryBtn.text = getString(
                        if (st.isPaired || st.needsPairingRepair) R.string.setup_step2_start_repair else R.string.setup_step2_start,
                    )
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing(force = st.isPaired) }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = getString(R.string.setup_step2_back_token)
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = getString(R.string.setup_step2_help_title)
                setupHelp.text = getString(R.string.setup_step2_help_body)
            }
            else -> {
                setupStepHeader.text = getString(R.string.setup_step3_header)
                setupTitle.text = getString(R.string.setup_step3_title, st.museName)
                setupStatus.text = getString(R.string.setup_step3_status, st.nodeId, st.linkStatusText)
                setupPrimaryBtn.text = getString(R.string.setup_step3_start)

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = getString(R.string.setup_step3_help_title)
                setupHelp.text = getString(R.string.setup_step3_help_body, st.wakeWord.name, st.museName)
            }
        }
    }

    private fun TextView.selectOption(selected: Boolean) {
        if (tag == selected) return
        tag = selected
        isSelected = selected
        setTextColor(if (selected) ink else Color.WHITE)
        background = if (selected) roundedBg(mint, 24f) else settingsButtonBackground()
    }

    private fun formatThreshold(value: Int) = String.format(Locale.ROOT, "%.2f", value / 100f)

    private fun renderSettings(st: EchoMuseUiState) {
        settingsList.visibility = if (st.wakeTuning) View.GONE else View.VISIBLE
        if (st.wakeTuning) {
            tuning.render(st)
            return
        }
        tuning.visibility = View.GONE
        val selectedChat = st.chats?.selected
        chatButton.text = when (selectedChat) {
            null -> getString(R.string.settings_chat_load_error)
            ChatTargets.MAIN -> getString(R.string.chat_main) + "  ▾"
            else -> selectedChat + "  ▾"
        }
        chatButton.isEnabled = st.isPaired && st.chats != null
        wakeSwitch.isChecked = st.wakeWordEnabled
        cameraSwitch.isChecked = st.cameraEnabled
        remoteCameraSwitch.isChecked = st.cameraEnabled && st.remoteCameraEnabled
        remoteCameraSwitch.isEnabled = st.cameraEnabled
        ongoingSoundRow.alpha = if (st.autoCalls) 1f else 0.4f
        ongoingSoundBar.progress = st.ongoingSoundFrom - RoomNoise.ONGOING_CHOICES.first
        ongoingSoundValue.text = "${st.ongoingSoundFrom}"
        quietTimeRow.alpha = ongoingSoundRow.alpha
        quietTimeBar.progress = (st.quietSeconds - RoomNoise.QUIET_SECONDS.first) / RoomNoise.QUIET_STEP_SECONDS
        quietTimeValue.text = getString(R.string.settings_seconds, st.quietSeconds)
        remoteCameraRow.alpha = if (st.cameraEnabled) 1f else 0.4f
        autoCallsSwitch.isChecked = st.autoCalls
        wakePausesSwitch.isChecked = st.wakePausesForSounds
        holdsMicSwitch.isChecked = st.holdsMicInReply
        readsIphoneSwitch.isChecked = st.readsIphone
        checksNumbersSwitch.isChecked = st.checksNumbers
        noticeAppsPanel.render(st.noticeApps, st.readsIphone, st.appIcons)
        noticeAppsButton.text = NoticeAppsPanel.summary(this, st.noticeApps, st.readsIphone)
        noticeVolumeRow.alpha = if (st.readsIphone) 1f else 0.4f
        noticeVolumeBar.isEnabled = st.readsIphone
        val noticeVolume = st.noticeVolume ?: EchoMuseRuntime.volumePercent()
        // While the user drags it, the bar is ahead of this.
        if (!noticeVolumeBar.isPressed) noticeVolumeBar.progress = (noticeVolume / 5f).roundToInt()
        noticeVolumeValue.text = getString(R.string.settings_transparency_percent, noticeVolume)
        noticeVolumeNote.setText(if (st.noticeVolume == null) R.string.settings_notice_volume_same else R.string.settings_notice_volume_own)
        phoneReachSwitch.isChecked = st.phoneReach == true
        phoneMusicButton?.apply {
            setText(when {
                st.phoneMusicAsked == true -> R.string.settings_phone_music_asked
                st.phoneMusicAsked == false -> R.string.settings_phone_music_ending
                st.phoneMusic == true -> R.string.settings_phone_music_end
                st.phoneMusic == null -> R.string.settings_phone_away
                else -> R.string.settings_phone_music_connect
            })
            isEnabled = st.phoneMusic != null && st.phoneMusicAsked == null
            alpha = if (isEnabled) 1f else 0.45f
        }
        autoNightSwitch.isChecked = st.autoNightDim
        talkButtonSwitch.isChecked = st.talkButton
        motionsSwitch.isChecked = st.motionsEnabled
        val pause = st.motionPause
        motionsNote.visibility = if (pause == null) View.GONE else View.VISIBLE
        if (pause != null) motionsNote.text = when {
            pause.untilMs == MotionSet.STOPPED -> getString(R.string.settings_motions_stopped)
            else -> getString(if (pause.limited) R.string.settings_motions_limited else R.string.settings_motions_paused,
                SimpleDateFormat("M/d", Locale.getDefault()).format(Date(pause.untilMs)))
        }
        showSpecials(st)
        motionsValue.text = if (st.motionsEnabled) getString(R.string.settings_motions_count, st.standbyMotions.size, MotionSet.MAX) else ""
        avatarColorButtons.forEachIndexed { i, button -> button.selectOption((i == 1) == st.avatarBlack) }
        bubbleColorButtons.forEachIndexed { i, button -> button.isSelected = i == st.bubbleColor.ordinal }
        cardsSwitch.isChecked = st.cards.enabled
        cardRows.forEach { it.alpha = if (st.cards.enabled) 1f else 0.45f }
        cardSecondsButtons.forEachIndexed { i, button -> button.selectOption(CardSettings.SECONDS[i] == st.cards.seconds) }
        cardKinds.text = getString(R.string.settings_cards_count, st.cards.kinds.size, CardKind.entries.size)
        cardPicker.show(st.cards.kinds)
        weatherSwitch.isChecked = st.weather.enabled
        val region = st.weather.region
        regionCode.text = region?.let { "〒" + it.postalCode.take(3) + "-" + it.postalCode.drop(3) }.orEmpty()
        regionValue.text = region?.fullName(isJapanese()) ?: getString(R.string.settings_region_unset)
        showAxis(st)
        earlyFromBar.progress = EarlyWarnings.CHOICES.indexOf(st.earlyWarningFrom)
        earlyFromValue.text = st.earlyWarningFrom.label(isJapanese())
        quakeFromBar.progress = DisasterRules.QUAKE_CHOICES.indexOf(st.quakeFrom)
        quakeFromValue.text = st.quakeFrom.label(isJapanese())
        quakeNightFromBar.progress = DisasterRules.QUAKE_CHOICES.indexOf(st.quakeNightFrom)
        quakeNightFromValue.text = st.quakeNightFrom.label(isJapanese())
        earlySoundSwitch.isChecked = st.earlyWarningSound
        wakeWordButton.text = st.wakeWord.name + "  ▾"
        sensitivityRow.isEnabled = st.wakeWordEnabled
        sensitivityRow.alpha = if (st.wakeWordEnabled) 1f else 0.45f
        sensitivityValue.text = presets(st.wakeWord.levels)[st.wakeThreshold]?.let { getString(it) }
            ?: getString(R.string.settings_sensitivity_custom, formatThreshold(st.wakeThreshold))
        callMusicBar.progress = st.callMusicPercent / 5
        callMusicValue.text = getString(R.string.settings_transparency_percent, st.callMusicPercent)
        voiceBoostBar.progress = st.voiceBoost / 2
        voiceBoostValue.text = if (st.voiceBoost == 0) getString(R.string.settings_voice_boost_none) else getString(R.string.settings_voice_boost_db, st.voiceBoost)
        transparencyBar.progress = (st.avatarTransparency / 10f).roundToInt()
        transparencyValue.text = getString(R.string.settings_transparency_percent, st.avatarTransparency)
        val background = st.standbyBackground
        val backgroundName = background.trimEnd('/').substringAfterLast('/')
        backgroundValue.text = when {
            background.isEmpty() -> getString(R.string.background_default)
            background.endsWith("/") -> getString(R.string.background_rotating, backgroundName)
            else -> backgroundName
        } + "  ▾"
        limitButtons.forEachIndexed { i, button -> button.selectOption(CallLimit.CHOICES[i] == st.callLimitMinutes) }
        modeButtons.forEachIndexed { i, button -> button.selectOption((i == 1) == st.videoCallEnabled) }
        tokenStatus.text = if (st.hasSdkToken) getString(R.string.settings_token_registered) else getString(R.string.settings_token_unregistered)
        pairStatus.text = st.bleName + " • " + if (st.isPaired) st.linkStatusText else getString(R.string.settings_pair_disconnected)
    }

    private fun stillCacheKey(assets: AvatarAssets): String? {
        val file = assets.stillFile?.takeIf { it.isFile } ?: return null
        return "${assets.ownerKey}|${file.absolutePath}|${assets.revision}|${assets.stillVersion}|${file.lastModified()}|${file.length()}"
    }

    private fun avatarTransparency(st: EchoMuseUiState) = if (keyingFailed) 0 else st.avatarTransparency

    private fun onKeyingFailed() {
        keyingFailed = true
        renderState(EchoMuseRuntime.state.value)
    }

    // With a transparent clip, the still picture behind it would show through as a second character.
    private fun covered(video: TextureView, clip: File?) = clip != null && video.visibility == View.VISIBLE && video.alpha > HIDDEN && video.tag == true

    /** Whether the standby screen has no picture of its clip yet. An old one is hidden, see [showClip]. */
    private fun standbyWaits() = fadingClip == null && clip?.drawn != true &&
        listOf(standbyAvatarVideo, standbyAvatarVideoTop).all { it.visibility != View.VISIBLE || it.alpha == HIDDEN }

    private fun confirmSpecial(kind: Motion.Kind, delete: Boolean) {
        val body = if (delete) R.string.dialog_special_delete else if (EchoMuseRuntime.state.value.specialMotions.any { it.kind == kind }) R.string.dialog_special_remake else R.string.dialog_special_make
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(specialNames.getValue(kind)))
            .setMessage(getString(body) + if (!delete && EchoMuseRuntime.state.value.motionPause != null) "\n\n" + getString(R.string.dialog_special_paused) else "")
            .setPositiveButton(getString(if (delete) R.string.settings_special_delete else R.string.dialog_special_start)) { _, _ ->
                if (delete) EchoMuseRuntime.removeMotion(kind) else EchoMuseRuntime.remakeMotion(kind)
            }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun showSpecials(st: EchoMuseUiState) {
        for ((kind, row) in specialRows) {
            val there = st.specialMotions.any { it.kind == kind }
            val making = kind == st.specialMaking
            val waiting = kind in st.specialWaiting
            val off = when {
                !st.motionsEnabled -> R.string.settings_special_off
                kind.camera && !st.cameraEnabled -> R.string.settings_special_no_camera
                kind.phone && st.phoneReach == null -> R.string.settings_special_no_phone
                else -> null
            }
            row.note.text = getString(off ?: when {
                making -> if (there) R.string.settings_special_remaking else R.string.settings_special_first
                waiting -> R.string.settings_special_later
                there -> R.string.settings_special_there
                kind in st.specialRemoved -> R.string.settings_special_removed
                else -> R.string.settings_special_missing
            })
            row.make.text = getString(when {
                making -> R.string.settings_special_making
                waiting -> R.string.settings_special_waiting
                there -> R.string.settings_special_remake
                else -> R.string.settings_special_make
            })
            row.make.isEnabled = off == null && !making && !waiting
            row.delete.isEnabled = there
            for (button in listOf(row.make, row.delete)) button.alpha = if (button.isEnabled) 1f else 0.45f
        }
    }

    private fun ensureStillBitmapLoaded(assets: AvatarAssets, keyed: Boolean) {
        val key = stillCacheKey(assets)?.let { "$it|$keyed" }
        if (key == loadedStillKey) return
        loadedStillKey = key
        val path = assets.stillFile?.takeIf { it.isFile }?.absolutePath
        loadedStillBitmap = if (path != null) {
            try {
                BitmapFactory.decodeFile(path)?.let { if (keyed) removeWhite(it) else it }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun removeWhite(picture: Bitmap): Bitmap {
        val w = picture.width
        val h = picture.height
        val pixels = IntArray(w * h)
        picture.getPixels(pixels, 0, w, 0, 0, w, h)
        WhiteKey.apply(pixels, w, h)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun bindLiveVideo(texture: SurfaceTexture, w: Int, h: Int, keyed: Boolean) {
        releaseLiveVideo()
        liveKeyed = keyed
        if (keyed) {
            liveKeyer = KeyedVideo(texture, w, h, WhiteKey.LIVE, { EchoMuseRuntime.attachVideoSurface(it) }, ::onKeyingFailed)
        } else {
            val surface = Surface(texture)
            callLiveSurface = surface
            EchoMuseRuntime.attachVideoSurface(surface)
        }
    }

    private fun releaseLiveVideo() {
        EchoMuseRuntime.attachVideoSurface(null)
        liveKeyer?.release()
        liveKeyer = null
        callLiveSurface?.release()
        callLiveSurface = null
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                clipIn(view)?.player?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (clipIn(view) != null) releaseClip()
                view.tag = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                val clip = clipIn(view)
                // Making the view visible also updates it once, with an old frame.
                if (clip != null && !clip.drawn && ++clip.updates == 2) view.post { onClipDrawn(clip) }
                if (view.tag == true) return
                view.tag = true
                // This runs while the view is being drawn, so change other views afterwards.
                view.post { if (resumed) renderState(EchoMuseRuntime.state.value) }
            }
        }
    }

    private class Clip(val view: TextureView, val file: File, val assets: AvatarAssets, val keyed: Boolean) {
        val player = MediaPlayer()
        var keyer: KeyedVideo? = null
        var updates = 0
        val drawn get() = updates >= 2
        /** Set for a clip that goes with the camera, which starts and ends at a certain time. */
        var act: CameraAct? = null
        var prepared = false
        fun shows(file: File?, assets: AvatarAssets, keyed: Boolean) =
            this.file == file && this.assets == assets && this.keyed == keyed

        fun release() {
            player.release()
            keyer?.release()
        }
    }

    private fun clipIn(view: TextureView) = clip?.takeIf { it.view === view } ?: fadingClip?.takeIf { it.view === view }

    /** With [fade], the new clip starts in the other of [view] and [top], and appears once it has been drawn. */
    private fun showClip(
        view: TextureView, file: File?, st: EchoMuseUiState, top: TextureView? = null, fade: Boolean = false,
    ) {
        val assets = st.avatarAssets
        val keyed = avatarTransparency(st) > 0
        val current = clip?.takeIf { it.view === view || it.view === top }
        if (current != null && current.shows(file, assets, keyed)) return
        if (fade && top != null && file != null && resumed && current != null) {
            val leaving = fadingClip
            if (leaving != null && leaving.shows(file, assets, keyed)) {
                clip = leaving
                fadingClip = current
                if (current.drawn) crossfade() else endFade()
                return
            }
            if (current.drawn && current.keyed == keyed) {
                endFade()
                val next = if (current.view === view) top else view
                next.alpha = HIDDEN
                next.visibility = View.VISIBLE
                // The first time, onSurfaceTextureAvailable renders again.
                if (next.surfaceTexture == null) return
                fadingClip = current
                startClip(next, file, st, keyed)
                return
            }
        }
        // Without a fade, the last frame stays until the new clip is drawn. On the standby screen,
        // a frame from before a call may show another clip, so it is hidden.
        val target = current?.view ?: view
        // Nor does it belong to the camera.
        val outdated = (top === standbyAvatarVideoTop || file != null && file == st.cameraAct?.clip?.file) && current?.drawn != true
        releaseClip()
        if (outdated) target.alpha = HIDDEN
        view.visibility = if (file != null && target === view) View.VISIBLE else View.GONE
        top?.visibility = if (file != null && target === top) View.VISIBLE else View.GONE
        if (!resumed || file == null || target.surfaceTexture == null) return
        startClip(target, file, st, keyed)
    }

    private fun startClip(view: TextureView, file: File, st: EchoMuseUiState, keyed: Boolean) {
        val texture = view.surfaceTexture ?: return
        val started = Clip(view, file, st.avatarAssets, keyed)
        clip = started
        started.act = st.cameraAct?.takeIf { it.clip.file == file }
        if (keyed) {
            started.keyer = KeyedVideo(texture, view.width, view.height, WhiteKey.MEDIA,
                { if (started === clip || started === fadingClip) playClip(started, it) }, ::onKeyingFailed)
        } else {
            val surface = Surface(texture)
            playClip(started, surface)
            surface.release()
        }
    }

    private fun playClip(started: Clip, surface: Surface) {
        val player = started.player
        try {
            player.setDataSource(started.file.absolutePath)
            player.setSurface(surface)
            player.setVolume(0f, 0f)
            // A silent clip would count as music too, and hide whether a phone plays through this device.
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build(),
            )
            player.isLooping = started.act == null
            player.setOnCompletionListener { if (started.act?.clip?.kind == Motion.Kind.VIDEO) filmOn(it) }
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clip?.player) applyAspectFitMatrix(started.view, w, h)
            }
            player.setOnPreparedListener {
                started.prepared = true
                if (it !== clip?.player && it !== fadingClip?.player) return@setOnPreparedListener
                val act = started.act
                if (act == null) it.start() else startAct(started, act)
            }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clip?.player || mp === fadingClip?.player) releaseClip()
                giveUpAct(started)
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releaseClip()
            giveUpAct(started)
        }
    }

    /** Whether [clip] shows the avatar with its own camera. */
    private fun actsIn(clip: Clip?, st: EchoMuseUiState) = clip?.act != null && clip.act?.id == st.cameraAct?.id

    /** The avatar goes on as usual for the rest of this shot or phone call. */
    private fun giveUpAct(failed: Clip) {
        val act = failed.act
        if (act != null) failedAct = act.id
        else if (EchoMuseRuntime.state.value.specialMotions.any { it.kind.phone && it.file == failed.file }) failedPhone = failed.file
        else return
        callContainer.post { if (resumed) renderState(EchoMuseRuntime.state.value) }
    }

    /** The countdown begins, or the next shot does while the clip of the last one is still there. */
    private fun followAct(shown: Clip, act: CameraAct) {
        val before = shown.act
        if (before == act) return
        shown.act = act
        if (!shown.prepared) return
        // The first picture of the clip, until the countdown runs.
        if (before?.startsAtMs != null && before.id != act.id && act.startsAtMs == null) {
            shown.player.pause()
            shown.player.seekTo(0)
        }
        startAct(shown, act)
    }

    /** Skips what is over, so that the avatar takes its picture together with the camera. */
    private fun startAct(shown: Clip, act: CameraAct) {
        val at = act.position(SystemClock.elapsedRealtime()) ?: return
        if (at > ACT_LATE_MS) shown.player.seekTo(at, MediaPlayer.SEEK_CLOSEST)
        shown.player.start()
    }

    private fun filmOn(player: MediaPlayer) {
        player.seekTo(CameraAct.FILMING_MS, MediaPlayer.SEEK_CLOSEST)
        player.start()
    }

    private fun onClipDrawn(drawn: Clip) {
        if (drawn !== clip) return
        // The live video and the still picture make room.
        if (drawn.act != null) callContainer.post { if (resumed) renderState(EchoMuseRuntime.state.value) }
        if (drawn.file == drawn.assets.workingClip) CallTimeline.record("working clip drawn")
        if (fadingClip != null) return crossfade()
        drawn.view.alpha = 1f
        if (drawn.view === standbyAvatarVideo || drawn.view === standbyAvatarVideoTop) standbyAvatarImage.visibility = View.GONE
    }

    private fun crossfade() {
        val appearing = clip ?: return
        val leaving = fadingClip ?: return
        // An opaque lower clip can stay as it is. Under a clip with a transparent background, it would be seen.
        val upper = if (appearing.view === callAvatarVideoTop || appearing.view === standbyAvatarVideoTop) appearing else leaving
        val lower = if (upper === appearing) leaving else appearing
        if (lower.keyed) lower.view.animate().alpha(if (lower === appearing) 1f else HIDDEN).setDuration(FADE_MS)
        else lower.view.alpha = 1f
        upper.view.animate().alpha(if (upper === appearing) 1f else HIDDEN).setDuration(FADE_MS).withEndAction(::endFade)
    }

    private fun endFade() {
        listOfNotNull(clip, fadingClip).forEach {
            it.view.animate().cancel()
            it.view.alpha = 1f
        }
        val leaving = fadingClip ?: return
        fadingClip = null
        leaving.view.visibility = View.GONE
        leaving.release()
    }

    private fun releaseClip() {
        endFade()
        clip?.release()
        clip = null
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
