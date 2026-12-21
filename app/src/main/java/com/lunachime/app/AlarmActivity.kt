package com.lunachime.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.lunachime.app.data.AppRepository
import com.lunachime.app.runtime.AlarmRuntime
import com.lunachime.app.runtime.AlarmSession
import com.lunachime.app.ui.LunaChimeTheme
import com.lunachime.app.ui.time
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AlarmActivity : ComponentActivity() {
    private lateinit var repo: AppRepository
    private var presenting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = AppRepository.get(this)
        if (repo.runtime.value.active == null || (savedInstanceState == null && !matchesActiveSession(intent))) {
            closeAlarmTask()
            return
        }
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION") // API 26 only supports window flags for lock screen presentation.
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        enableEdgeToEdge()
        if (savedInstanceState == null) handleAction(intent)
        setContent {
            val runtime by repo.runtime.collectAsState()
            val state by repo.state.collectAsState()
            val session = runtime.active
            BackHandler(enabled = session != null) { }
            LaunchedEffect(session?.id) {
                if (session == null && repo.runtime.value.active == null) closeAlarmTask()
            }
            LunaChimeTheme(state.preferences) {
                if (session != null) {
                    SideEffect {
                        window.attributes = window.attributes.apply { screenBrightness = if (session.settings.bool("brightnessOverride")) session.settings.int("brightness") / 100f else -1f }
                        if (session.settings.bool("keepScreenOn")) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        val insets = WindowCompat.getInsetsController(window, window.decorView)
                        val lightBackground = color(session.settings.string("backgroundColor"), defaultAlarmBackground).luminance() > 0.179f
                        insets.isAppearanceLightStatusBars = lightBackground
                        insets.isAppearanceLightNavigationBars = lightBackground
                        if (session.fullScreen) {
                            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                            insets.hide(WindowInsetsCompat.Type.statusBars())
                        } else insets.show(WindowInsetsCompat.Type.statusBars())
                    }
                    RingingScreen(session, repo)
                }
            }
        }
    }

    private fun closeAlarmTask() {
        stopPresenting()
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) {
            visibleInstances++
            presenting = true
        }
    }

    override fun onStop() {
        stopPresenting()
        super.onStop()
    }

    private fun stopPresenting() {
        if (presenting) {
            visibleInstances--
            presenting = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (matchesActiveSession(intent)) {
            setIntent(intent)
            handleAction(intent)
        }
    }

    private fun matchesActiveSession(intent: Intent): Boolean {
        val session = repo.runtime.value.active ?: return false
        return intent.getStringExtra(EXTRA_SESSION_ID) == session.id
    }

    private fun handleAction(intent: Intent) {
        val action = intent.action?.removePrefix("com.lunachime.")
        if (action == "DISMISS" || action == "SNOOZE") intent.getStringExtra(EXTRA_SESSION_ID)?.let { AlarmRuntime.requestAction(this, action, it) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            val session = repo.runtime.value.active
            if (session != null) {
                val action = session.settings.string("volumeKeyAction")
                if (event?.repeatCount == 0 && action != "NONE") AlarmRuntime.requestAction(this, action, session.id)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val EXTRA_SESSION_ID = "sessionId"
        private var visibleInstances = 0
        internal val isVisible: Boolean get() = visibleInstances > 0

        internal fun intent(context: Context, session: AlarmSession, action: String = "OPEN"): Intent =
            Intent(context, AlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setAction("com.lunachime.$action")
                .setData("lunachime://ring/${Uri.encode(session.id)}/$action".toUri())
                .putExtra(EXTRA_SESSION_ID, session.id)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RingingScreen(session: AlarmSession, repo: AppRepository) {
    val state by repo.state.collectAsState()
    val scope = rememberCoroutineScope()
    val settings = session.settings
    val background = color(settings.string("backgroundColor"), defaultAlarmBackground)
    val foreground = color(settings.string("textColor"), Color.White)
    val accent = color(settings.string("accentColor"), Color(0xFF93CFC4))
    var clock by remember { mutableStateOf(LocalTime.now()) }
    var answer by remember(session.id, session.challenge?.prompt) { mutableStateOf("") }
    var error by remember(session.id) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var revealUntil by remember(session.id, session.challenge?.prompt) { mutableLongStateOf(System.currentTimeMillis() + 5000) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { clock = LocalTime.now(); now = System.currentTimeMillis(); delay(250) } }
    val challenge = session.challenge
    val revealing = challenge?.type == "MEMORY" && now < revealUntil
    val showAnswerFooter = challenge != null && challenge.type != "TAP" && WindowInsets.isImeVisible

    fun submitAnswer() {
        val submitted = answer
        if (busy || revealing || submitted.isEmpty()) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { AlarmRuntime.submitAnswer(repo.context, session.id, submitted) }
            val correct = result.getOrDefault(false)
            error = result.exceptionOrNull()?.message ?: if (correct) null else "Try again"
            if (correct) answer = ""
            busy = false
        }
    }

    val checkAnswerButton: @Composable () -> Unit = {
        Button(
            enabled = !busy && !revealing && answer.isNotEmpty(),
            onClick = ::submitAnswer,
            modifier = Modifier.fillMaxWidth().height(54.dp),
        ) { Text("Check answer") }
    }
    val scheme = MaterialTheme.colorScheme.copy(primary = accent, onPrimary = background, surface = background, onSurface = foreground, background = background, onBackground = foreground, onSurfaceVariant = foreground.copy(alpha = .7f), outline = foreground.copy(alpha = .35f))
    MaterialTheme(colorScheme = scheme) {
        Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Spacer(Modifier.height(12.dp))
                Text(if (session.preview) "ALARM PREVIEW" else when (session.stage.name) { "PRE" -> "PRE-ALARM"; "POST" -> "POST-ALARM"; else -> stringResource(R.string.app_name).uppercase() }, color = accent, style = MaterialTheme.typography.labelLarge, letterSpacing = 3.sp)
                Text(time(clock, state.preferences), color = foreground, fontSize = if (settings.string("clockStyle") == "LARGE") 64.sp else 40.sp, fontWeight = FontWeight.Light)
                Text(session.label, color = foreground, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                if (settings.bool("showMessage") && session.message.isNotEmpty()) Text(session.message, color = foreground.copy(alpha = .8f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                if (session.snoozeCount > 0) Text("Snooze ${session.snoozeCount}", color = accent)
                if (challenge != null) {
                    HorizontalDivider(color = foreground.copy(alpha = .15f))
                    Text(if (session.pendingAction == "SNOOZE") "Complete to snooze" else "Complete to dismiss", color = accent, style = MaterialTheme.typography.labelLarge)
                    if (challenge.type in setOf("MATH", "MEMORY")) Text("Round ${challenge.completed + 1} of ${settings.int("challengeCount")}", color = foreground.copy(alpha = .65f))
                    when (challenge.type) {
                        "TAP" -> Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch { val result = withContext(Dispatchers.IO) { AlarmRuntime.submitAnswer(repo.context, session.id, "tap") }; error = result.exceptionOrNull()?.message; busy = false }
                        }, modifier = Modifier.fillMaxWidth().height(96.dp)) { Text("${(settings.int("challengeTapCount") - challenge.taps).coerceAtLeast(0)} taps remaining", fontSize = 24.sp) }
                        else -> {
                            Text(if (challenge.type == "MEMORY" && !revealing) "Enter the sequence" else challenge.prompt, color = foreground, fontSize = if (challenge.type == "TYPE") 20.sp else 28.sp, textAlign = TextAlign.Center)
                            if (challenge.type == "MEMORY") TextButton(onClick = { revealUntil = System.currentTimeMillis() + 5000; answer = "" }) { Text(if (revealing) "Memorize…" else "Show sequence again") }
                            OutlinedTextField(
                                value = answer, onValueChange = { answer = it; error = null }, label = { Text(if (challenge.type == "TYPE") "Type the phrase" else "Answer") },
                                enabled = !busy && !revealing, modifier = Modifier.fillMaxWidth(), singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    keyboardType = if (challenge.type == "TYPE") KeyboardType.Text else KeyboardType.NumberPassword,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submitAnswer() }),
                            )
                            if (!showAnswerFooter) checkAnswerButton()
                        }
                    }
                } else {
                    Button(onClick = { AlarmRuntime.requestAction(repo.context, "DISMISS", session.id) }, modifier = Modifier.fillMaxWidth().height(60.dp)) { Text("Dismiss", fontSize = 18.sp) }
                }
                if (settings.canSnooze(session.snoozeCount)) {
                    OutlinedButton(onClick = { AlarmRuntime.requestAction(repo.context, "SNOOZE", session.id) }, modifier = Modifier.fillMaxWidth().height(54.dp)) { Text("Snooze · ${settings.snoozeDurationMinutes(session.snoozeCount)} min") }
                } else if (settings.bool("snoozeEnabled")) Text("No snoozes remaining", color = foreground.copy(alpha = .6f))
                if (challenge != null && session.pendingAction == "SNOOZE") TextButton(onClick = { AlarmRuntime.requestAction(repo.context, "DISMISS", session.id) }) { Text("Dismiss instead") }
                val alarm = state.alarms.find { it.id == session.alarmId }
                if (!session.preview && alarm?.schedule?.type?.supportsSequenceSkips == true) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { repo.skipNext(session.alarmId, session.id) }
                                error = result.exceptionOrNull()?.message ?: "Next occurrence skipped"
                            }
                        }) { Text("Skip next") }
                        TextButton(onClick = {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { repo.skipRemainder(session.alarmId, session.id) }
                                error = result.exceptionOrNull()?.message ?: "Remaining sequence skipped"
                            }
                        }) { Text("Skip rest of sequence") }
                    }
                }
                if (!showAnswerFooter) error?.let { Text(it, color = accent, textAlign = TextAlign.Center) }
                if (session.preview) TextButton(onClick = { AlarmRuntime.requestAction(repo.context, "PREVIEW_STOP", session.id) }) { Text("End preview") }
                Spacer(Modifier.height(12.dp))
            }
            if (showAnswerFooter) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    error?.let { Text(it, color = accent, textAlign = TextAlign.Center) }
                    checkAnswerButton()
                }
            }
        }
    }
}

private val defaultAlarmBackground = Color(0xFF14181B)

private fun color(value: String, fallback: Color): Color = runCatching { Color(value.toColorInt()) }.getOrDefault(fallback)
