package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneEnded
import jp.nuits.echomuse.phone.PhoneNotice
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.AvatarAssets

enum class ScreenStage {
    SETUP,
    STANDBY,
    CALL,
}

enum class CallPhase {
    IDLE,
    CONNECTING,
    WAKING_VM,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class ErrorSeverity {
    NONE,
    NETWORK_WARNING,
    AUTH_REQUIRED,
}

/**
 * What a score has to reach now, from 0 to 1. While a sound goes on in the room ([ongoing]), it is always [WAKE_OFFSET] more,
 * even above what the user can choose. The setting stays as it is. The detectors take no threshold of 1.
 */
internal fun EchoMuseUiState.wakeThresholdNow(ongoing: Boolean): Float =
    (if (ongoing) (wakeThreshold + WAKE_OFFSET).coerceAtMost(99) else wakeThreshold) / 100f

/** In hundredths. */
private const val WAKE_OFFSET = 10

data class EchoMuseUiState(
    val initialized: Boolean = false,
    val hasMicPermission: Boolean = false,
    /** The app has just started and its screen is black until the start sound begins. See [StartSound.holdScreen]. */
    val starting: Boolean = true,
    val bleName: String = "MuseGadget------",
    val nodeId: String = "gadget-------",
    val hasSdkToken: Boolean = false,
    val sdkTokenFingerprint: String = "Not set",
    val sdkTokenMasked: String = "",
    val isPaired: Boolean = false,
    val needsPairingRepair: Boolean = false,
    val pairedOwnerKey: String = "",
    val chats: ChatTargets? = ChatTargets(),
    val activeChatName: String = "",
    val pairedUsername: String = "",
    val museName: String = "Muse",
    val linkConnected: Boolean = false,
    val suspendedVmId: String? = null,
    val linkStatusText: String = "Unpaired",
    val pairingWindowOpen: Boolean = false,
    val pairingRemainingSec: Int = 0,
    val pairingStatusText: String = "",
    val wakeWordEnabled: Boolean = true,
    val wakeWords: List<WakeWord> = listOf(WakeWord.HEY_MUSE),
    val wakeWord: WakeWord = WakeWord.HEY_MUSE,
    val wakeThreshold: Int = WakeTest.DEFAULT,
    val wakeTuning: Boolean = false,
    val wakeTest: WakeTest? = null,
    /** The test for which the user has been asked to talk. */
    val wakeTestReady: WakeTest? = null,
    /** The device leaves out its own sounds when it listens for the wake word. */
    val wakePausesForSounds: Boolean = false,
    val wakeListeningActive: Boolean = false,
    val hardwareMicMuted: Boolean = false,
    val micRms: Int = 0,
    val lastWakeScore: Float = 0f,
    val callPhase: CallPhase = CallPhase.IDLE,
    /** A voice reply is playing or about to play. */
    val replyQueued: Boolean = false,
    /** What Muse is doing while it works, in the words of the chat. Empty if unknown. */
    val workText: String = "",
    /** Muse gets ready to speak first in a call. Then [workText] is not shown. */
    val callPreparing: Boolean = false,
    /** Muse speaks first in a call, with the microphone closed, until the ready sound. */
    val museOpens: Boolean = false,
    val transcriptText: String = "",
    /** Parts of the transcript that the user said. */
    val transcriptUserParts: List<IntRange> = emptyList(),
    /** Emojis in the transcript that Muse gave to what the user said. */
    val transcriptReactions: List<IntRange> = emptyList(),
    /** Stands in the transcript for what the user is saying, until its text arrives. */
    val transcriptWaiting: IntRange? = null,
    /** Shown instead of the transcript until Muse answers the next request. */
    val callPicture: Drawable? = null,
    /** The picture comes from the chat, not from a command. */
    val callPictureFromChat: Boolean = false,
    /** Disaster information that opened the call screen by itself, or a picture just taken without a call. A call and its pictures cover it. */
    val alertPanel: Drawable? = null,
    /** An earthquake early warning. It covers everything. */
    val earlyWarning: EarlyWarningScreen? = null,
    /** The least shaking to warn of. */
    val earlyWarningFrom: Shaking = EarlyWarnings.DEFAULT,
    val earlyWarningSound: Boolean = true,
    /** From which intensity at the place of the user a report on an earthquake appears by itself. */
    val quakeFrom: Shaking = DisasterRules.QUAKE_DEFAULT,
    /** The same in night mode. Never below [quakeFrom]. */
    val quakeNightFrom: Shaking = DisasterRules.QUAKE_NIGHT_DEFAULT,
    /** Set while the camera is on for the user. */
    val callCamera: CameraShot? = null,
    /** What the camera took last without a call. It is on the screen while it is also [alertPanel]. */
    val remotePicture: Drawable? = null,
    val hangupSeconds: Int = 0,
    /** Since when the user can talk in this call, as [System.nanoTime] in milliseconds, or null before that. */
    val callTalkSince: Long? = null,
    /** The microphone stays closed between the sentences of a reply in a voice call. */
    val holdsMicInReply: Boolean = false,
    /** What the user chose in the settings, see [CallLimit]. */
    val callLimitMinutes: Int = CallLimit.DEFAULT,
    /** The limit with which the present call started. */
    val thisCallLimitMs: Long = CallLimit.DEFAULT * 60_000L,
    val pinnedNotice: String = "",
    /** Muse wrote or cleared [pinnedNotice] during the current call, see [noteAfterCall]. */
    val noteWrittenInCall: Boolean = false,
    /** What Muse said of its own accord and the user has not read yet, oldest first. */
    val notices: List<MuseNotice> = emptyList(),
    /** IDs of [notices] that the device is about to tell in a call. The standby screen shows them only if they are still unread afterwards. */
    val heldNotices: Set<String> = emptySet(),
    /** A talk from the phone that waits on the standby screen. */
    val talk: ContinuedTalk? = null,
    /** The user reads it as a card of the standby screen. It stays there for a moment after it has left [notices]. */
    val openNotice: MuseNotice? = null,
    /** The device starts calls by itself: for a new notice in a quiet room, and for a report on a disaster. */
    val autoCalls: Boolean = true,
    /** The room has been quiet and nothing else has kept a new notice from starting a call for a moment. See [startsCallNow]. */
    val autoCallReady: Boolean = false,
    /** From this level on, a sound that goes on keeps the device from starting a call. See [RoomNoise.ongoingFrom]. */
    val ongoingSoundFrom: Int = RoomNoise.ONGOING_FROM_RMS,
    /** It has to be quiet for this long before the device starts a call. See [RoomNoise.quietMs]. */
    val quietSeconds: Int = (RoomNoise.WINDOW_MS / 1_000).toInt(),
    val nightDimEnabled: Boolean = false,
    val autoNightDim: Boolean = false,
    /** Whether the standby screen has a button that starts a call. A touch of the avatar does the same. */
    val talkButton: Boolean = true,
    val videoCallEnabled: Boolean = false,
    /** Muse may use the camera when the user asks for it. */
    val cameraEnabled: Boolean = false,
    /** Muse may also use it without a call, when the user asks in the chat. Counts only with [cameraEnabled]. */
    val remoteCameraEnabled: Boolean = false,
    /** Volume of the music during a call, in percent of its volume before the call. */
    val callMusicPercent: Int = CallVolume.DEFAULT_PERCENT,
    /** How loud the music is, in percent of the sound pressure of Echo Muse: Muse's voice, the notices and the chimes. See [CallVolume]. */
    val musicLevel: Int = CallVolume.DEFAULT_MUSIC_LEVEL,
    /** Transparency of the white avatar background in percent. 0 keeps the original white. */
    val avatarTransparency: Int = 100,
    /** Standby background, see BackgroundPictures. Empty shows the built-in scenery. */
    val standbyBackground: String = "",
    /** Muse makes more standby clips. */
    val motionsEnabled: Boolean = false,
    /** The avatar uses media on black instead of white: the official ones and the standby clips. */
    val avatarBlack: Boolean = false,
    /** The bubbles with what the user said in a call. */
    val bubbleColor: BubbleColor = BubbleColor.BROWN,
    /** Standby clips that Muse made, shown in turn with the official one. Empty while they are off. */
    val standbyMotions: List<Motion> = emptyList(),
    /** The clips for the camera and the phone, at most one of each kind. Empty while clips of Muse are off. */
    val specialMotions: List<Motion> = emptyList(),
    /** The one that Muse is making. */
    val specialMaking: Motion.Kind? = null,
    /** Those that the user wants anew, and that are next. */
    val specialWaiting: Set<Motion.Kind> = emptySet(),
    /** Those that the user deleted. */
    val specialRemoved: Set<Motion.Kind> = emptySet(),
    /** The device asks for no clips by itself for now, because Muse did not deliver. */
    val motionPause: MotionPause? = null,
    /** The one that the avatar plays now. */
    val cameraAct: CameraAct? = null,
    /** The last clip that was asked for with adb. The standby screen shows it once, whatever its kind. */
    val orderedMotion: Motion? = null,
    val weather: WeatherState = WeatherState(),
    val cards: CardSettings = CardSettings(),
    /** The card on the standby screen. Without one, the screen has the large clock. */
    val standbyCard: Drawable? = null,
    /** [standbyCard] came because of news or stayed after a call, so it also shows while the cards are off. */
    val cardArrived: Boolean = false,
    /** That card also shows in night mode, with the usual brightness: it is important enough, or stayed after a call at night. */
    val cardAtNight: Boolean = false,
    /** The app is on the screen, and the settings are not over it. */
    val standbyInFront: Boolean = false,
    /** The user is in the settings. */
    val settingsOpen: Boolean = false,
    /** The connection that brings disaster information. */
    val axis: AxisStatus = AxisStatus(),
    /** Music of a phone that plays through this device over Bluetooth. */
    val music: NowPlaying? = null,
    /** A call of the iPhone, which the user can take on this device. */
    val phone: PhoneCall? = null,
    /** What is known about its number. */
    val caller: CallerCheck? = null,
    /** Of the one in [phone] or [phoneEnded], from the contacts. */
    val phonePhoto: Bitmap? = null,
    /** Whether numbers that are not in the contacts are looked up. The user has to turn it on, because Muse gets them. */
    val checksNumbers: Boolean = false,
    /** The call that has just ended, for a moment. */
    val phoneEnded: PhoneEnded? = null,
    /** Just arrived on the iPhone. Muse gets it only as [NoticeVoice] and [IphoneHistory] allow. */
    val iphoneNotice: PhoneNotice? = null,
    /** The user is about to call somebody with the iPhone. */
    val dial: Dial? = null,
    /** Whether Muse's voice reads the notifications of the iPhone aloud. */
    val readsIphone: Boolean = true,
    /** How loud that is, in percent of the volume of Echo Muse, and at most as loud as 100% of it. 0 reads nothing. */
    val noticeRatio: Int = 100,
    /** The apps of the iPhone that have sent notifications, the latest first. */
    val noticeApps: List<NoticeApp> = emptyList(),
    val appIcons: AppIconSet = AppIconSet(),
    /** Whether this device connects to the phone by itself. Null where it cannot. */
    val phoneReach: Boolean? = null,
    /** Whether the phone is connected for its music. Null without a phone. */
    val phoneMusic: Boolean? = null,
    /** What was asked of it, until it is done. */
    val phoneMusicAsked: Boolean? = null,
    val avatarAssets: AvatarAssets = AvatarAssets(),
    val liveVideoActive: Boolean = false,
    val liveVideoWidth: Int = 0,
    val liveVideoHeight: Int = 0,
    val videoTransport: String = "",
    val errorSeverity: ErrorSeverity = ErrorSeverity.NONE,
    val errorMessage: String = "",
    val setupOverrideStep: Int? = null,
    val postHangupGuardUntilElapsedMs: Long = 0L,
) {
    internal fun observeVm(owner: String, vmId: String, suspended: Boolean): EchoMuseUiState {
        if (!isPaired || pairedOwnerKey != owner || linkConnected) return this
        // Keep the notice until the control link registers, even if the VM is already starting.
        if (suspendedVmId == vmId) return this
        if (!suspended) return copy(suspendedVmId = null)
        return copy(suspendedVmId = vmId, errorSeverity = ErrorSeverity.NONE, errorMessage = "")
    }

    val standbyNotices: List<MuseNotice>
        get() = notices.filter { it.id !in heldNotices }

    /** The IDs of the notices that may wake the avatar: those of Muse only by day, and a talk that goes on here at any time. */
    val stirringNotices: Set<String>
        get() = setOfNotNull(talk?.id) + if (nightDimEnabled) emptySet() else standbyNotices.map { it.id }

    /** The IDs of the notices that came or wait in night mode. They do not wake the avatar, also not when the night mode ends. */
    val quietNotices: Set<String>
        get() = if (nightDimEnabled) notices.mapTo(mutableSetOf()) { it.id } else emptySet()

    /** It is night mode and the avatar sleeps, which [motion] tells. */
    fun sleepsAtNight(motion: Motion.Kind?) = nightDimEnabled && motion == Motion.Kind.ASLEEP

    /** Below the large clock, nothing shows while the avatar sleeps at night. Only a call that rings does. */
    fun showsLowerRow(motion: Motion.Kind?) = !sleepsAtNight(motion) || iphoneNotice?.ringing == true

    /** A card came by itself and is visible, such as that of a news flash or an earthquake, or an early warning is. */
    val showsNews get() = earlyWarning != null || cardArrived && (cardAtNight || !nightDimEnabled)

    /** A notification of the iPhone is on the screen and may wake the avatar. Those of ignored apps never get here. */
    val iphoneStirs get() = iphoneNotice != null && !nightDimEnabled

    /** The camera takes a picture without a call, or shows for a moment what it took. */
    val remoteCamera get() = callPhase == CallPhase.IDLE && (callCamera?.remote == true || alertPanel != null && alertPanel === remotePicture)

    /** The user cannot talk before the ready sound, so there is no reason to interrupt Muse until then. */
    val canInterrupt get() = callPhase == CallPhase.SPEAKING && !museOpens

    /** A call waits for the user, who has turned off the microphone. */
    val listensMuted get() = hardwareMicMuted && callPhase == CallPhase.LISTENING

    /** A call of the iPhone, or one that has just ended. */
    val phoneOn get() = phone != null || phoneEnded != null

    /** That, or the card for calling somebody, takes the place of a card on the standby screen. */
    val phoneCard get() = phoneOn || dial != null

    val effectiveStage: ScreenStage
        get() = when {
            // Whatever was there comes back after the call.
            phone != null -> ScreenStage.STANDBY
            callPhase != CallPhase.IDLE || alertPanel != null || callCamera?.remote == true -> ScreenStage.CALL
            setupOverrideStep != null -> ScreenStage.SETUP
            !hasSdkToken || !isPaired -> ScreenStage.SETUP
            else -> ScreenStage.STANDBY
        }

    val effectiveSetupStep: Int
        get() = setupOverrideStep ?: if (!hasSdkToken) 1 else if (!isPaired) 2 else 3
}

/** Neither a call with Muse nor one of the iPhone. Only the earthquake early warning interrupts either of them. */
internal val EchoMuseUiState.noCall: Boolean
    get() = callPhase == CallPhase.IDLE && phone == null
