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
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.lunachime.core.AlarmStage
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
internal fun RingingScreen(session: AlarmSession, repo: AppRepository) {
    val state by repo.state.collectAsState()
    val scope = rememberCoroutineScope()
    val settings = session.settings
    val background = color(settings.string("backgroundColor"), defaultAlarmBackground)
    val foreground = color(settings.string("textColor"), Color.White)
    val accent = color(settings.string("accentColor"), Color(0xFF93CFC4))
    val challenge = session.challenge
    var clock by remember { mutableStateOf(LocalTime.now()) }
    var error by remember(session.id) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var answer by key(session.id, session.snoozeCount, challenge?.createdAt, challenge?.completed) {
        rememberSaveable { mutableStateOf("") }
    }
    var revealUntil by key(session.id, session.snoozeCount, challenge?.createdAt, challenge?.completed) {
        rememberSaveable { mutableLongStateOf(System.currentTimeMillis() + 5000) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            clock = LocalTime.now()
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    val revealing = challenge?.type == "MEMORY" && now < revealUntil
    val typing = challenge != null && challenge.type != "TAP" && WindowInsets.isImeVisible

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

    val scheme = MaterialTheme.colorScheme.copy(
        primary = accent, onPrimary = background, surface = background, onSurface = foreground,
        background = background, onBackground = foreground, onSurfaceVariant = foreground.copy(alpha = .7f),
        outline = foreground.copy(alpha = .35f),
    )
    MaterialTheme(colorScheme = scheme) {
        val prompt: @Composable () -> Unit = {
            if (challenge != null) {
                Text(
                    if (session.pendingAction == "SNOOZE") "Complete to snooze" else "Complete to dismiss",
                    color = accent, style = MaterialTheme.typography.labelLarge,
                )
                if (challenge.type == "MATH" || challenge.type == "MEMORY") {
                    Text("Round ${challenge.completed + 1} of ${settings.int("challengeCount")}", color = foreground.copy(alpha = .65f))
                }
                if (challenge.type != "TAP") {
                    Text(
                        if (challenge.type == "MEMORY" && !revealing) "Enter the sequence" else challenge.prompt,
                        color = foreground, fontSize = if (challenge.type == "TYPE") 20.sp else 28.sp, textAlign = TextAlign.Center,
                    )
                }
                if (challenge.type == "MEMORY") {
                    TextButton(onClick = { revealUntil = System.currentTimeMillis() + 5000; answer = "" }) {
                        Text(if (revealing) "Memorize…" else "Show sequence again")
                    }
                }
            }
        }
        val checkAnswer: @Composable (Modifier) -> Unit = { modifier ->
            Button(
                enabled = !busy && !revealing && answer.isNotEmpty(),
                onClick = ::submitAnswer,
                modifier = modifier.heightIn(min = 54.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) { Text("Check answer", textAlign = TextAlign.Center) }
        }
        val controls: @Composable (Boolean) -> Unit = { wide ->
            when (challenge?.type) {
                null -> Button(
                    onClick = { AlarmRuntime.requestAction(repo.context, "DISMISS", session.id) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                ) { Text("Dismiss", fontSize = 18.sp) }
                "TAP" -> Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { AlarmRuntime.submitAnswer(repo.context, session.id, "tap") }
                            error = result.exceptionOrNull()?.message
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                ) {
                    Text("${(settings.int("challengeTapCount") - challenge.taps).coerceAtLeast(0)} taps remaining",
                        fontSize = 24.sp, textAlign = TextAlign.Center)
                }
                else -> {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = answer, onValueChange = { answer = it; error = null },
                            label = { Text(if (challenge.type == "TYPE") "Type the phrase" else "Answer") },
                            enabled = !busy && !revealing, modifier = Modifier.weight(1f), singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = if (challenge.type == "TYPE") KeyboardType.Text else KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { submitAnswer() }),
                        )
                        if (wide) checkAnswer(Modifier.weight(.68f))
                    }
                    if (!wide && !typing) checkAnswer(Modifier.fillMaxWidth())
                }
            }
            if (wide && typing) error?.let { Text(it, color = accent, textAlign = TextAlign.Center) }
            if (settings.canSnooze(session.snoozeCount)) {
                OutlinedButton(
                    onClick = { AlarmRuntime.requestAction(repo.context, "SNOOZE", session.id) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                ) { Text("Snooze · ${settings.snoozeDurationMinutes(session.snoozeCount)} min") }
            } else if (settings.bool("snoozeEnabled")) Text("No snoozes remaining", color = foreground.copy(alpha = .6f))
            if (challenge != null && session.pendingAction == "SNOOZE") {
                TextButton(onClick = { AlarmRuntime.requestAction(repo.context, "DISMISS", session.id) }) { Text("Dismiss instead") }
            }
            val alarm = state.alarms.find { it.id == session.alarmId }
            if (!session.preview && alarm?.schedule?.type?.supportsSequenceSkips == true) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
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
            if (!typing) error?.let { Text(it, color = accent, textAlign = TextAlign.Center) }
            if (session.preview) {
                TextButton(onClick = { AlarmRuntime.requestAction(repo.context, "PREVIEW_STOP", session.id) }) { Text("End preview") }
            }
        }

        // Choose the layout before applying IME insets so focusing the answer never switches panes.
        BoxWithConstraints(
            Modifier.fillMaxSize().background(background).windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
            contentAlignment = Alignment.Center,
        ) {
            if ((maxWidth >= 480.dp && maxWidth > maxHeight) || maxWidth >= 900.dp) {
                val gap = if (maxWidth < 600.dp) 12.dp else 20.dp
                Row(
                    Modifier.widthIn(max = 1040.dp).fillMaxSize().imePadding().padding(horizontal = gap),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    AlarmPane(Modifier.weight(1f)) {
                        if (typing) prompt() else AlarmDetails(session, time(clock, state.preferences))
                    }
                    AlarmPane(Modifier.weight(1.15f)) {
                        if (!typing) prompt()
                        controls(true)
                    }
                }
            } else {
                Column(Modifier.widthIn(max = 600.dp).fillMaxSize().imePadding()) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        AlarmDetails(session, time(clock, state.preferences))
                        if (challenge != null) {
                            HorizontalDivider(color = foreground.copy(alpha = .15f))
                            prompt()
                        }
                        controls(false)
                        Spacer(Modifier.height(12.dp))
                    }
                    if (typing) {
                        Column(
                            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            error?.let { Text(it, color = accent, textAlign = TextAlign.Center) }
                            checkAnswer(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlarmPane(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) { content() }
}

@Composable
private fun AlarmDetails(session: AlarmSession, clock: String) {
    val settings = session.settings
    val accent = MaterialTheme.colorScheme.primary
    val foreground = MaterialTheme.colorScheme.onSurface
    val stage = if (session.preview) "ALARM PREVIEW" else when (session.stage) {
        AlarmStage.PRE -> "PRE-ALARM"
        AlarmStage.POST -> "POST-ALARM"
        AlarmStage.MAIN -> stringResource(R.string.app_name).uppercase()
    }
    Text(stage, color = accent, style = MaterialTheme.typography.labelLarge, letterSpacing = 3.sp, textAlign = TextAlign.Center)
    Text(
        clock, color = foreground, fontWeight = FontWeight.Light, maxLines = 1,
        autoSize = TextAutoSize.StepBased(
            minFontSize = 20.sp, maxFontSize = if (settings.string("clockStyle") == "LARGE") 64.sp else 40.sp,
            stepSize = 1.sp,
        ),
    )
    Text(session.label, color = foreground, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    if (settings.bool("showMessage") && session.message.isNotEmpty()) {
        Text(session.message, color = foreground.copy(alpha = .8f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
    if (session.snoozeCount > 0) Text("Snooze ${session.snoozeCount}", color = accent)
}

private val defaultAlarmBackground = Color(0xFF14181B)

private fun color(value: String, fallback: Color): Color = runCatching { Color(value.toColorInt()) }.getOrDefault(fallback)
