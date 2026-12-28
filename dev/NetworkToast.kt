// RET-35. Долгая загрузка и без сети: таймер состояний, тост и шторка на пейволе. Jetpack Compose.
//
// ЭТО ПРИМЕР. В приложении не запускался. Что проверено, написано на странице рядом.
// Значения взяты из спеки (spec.md). Чего в спеке нет, взято из прототипа и помечено «прототип».
//
// 1. NetUi — таймер состояний без интерфейса: события на входе, что показать на выходе.
// 2. NetUiHolder — обёртка для Compose: часы и озвучка.
// 3. NetworkToastHost, NetworkToast — место тоста на экране и сам тост.
// 4. PaywallNetwork, PaywallOfflineSheet — шторка и тост на пейволе.

package tv.viju.network

import android.os.SystemClock
import android.provider.Settings
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// region 1. Таймер состояний

enum class Toast(val title: String, val subtitles: List<String>) {
    Slow("Интернет медленный", listOf("Загружаем, держись рядом", "Ловим сигнал получше", "Попробуй переключить сеть")),
    Failed("Не получилось загрузить", listOf("Попробуй ещё раз или переключи сеть")),
    Offline("Интернет куда-то пропал", listOf("Проверь Wi‑Fi или мобильную сеть")),
    StillOffline("Интернета всё ещё нет", listOf("Попробуй чуть позже")),
    Back("Интернет вернулся", emptyList());          // подписи нет, тост однострочный

    val isRed get() = this == Failed || this == Offline || this == StillOffline
    val spoken get() = (listOf(title) + subtitles.take(1)).joinToString(". ")
}

/**
 * Resume — сплеш и «Возвращаемся к каналу».
 * NoCache — отдельный экран: сети нет, показать нечего. Плеера и тоста на нём нет.
 */
enum class Place { Resume, Home, NoCache }

/**
 * Loader — лоадер vijuTV. Frozen — кадр замер, затемнение 62 %, лоадер vijuTV.
 * Cover — без сети: обложка и название последнего просмотренного.
 * CoverLoading — сеть вернулась: та же обложка, затемнение 62 %, лоадер vijuTV поверх.
 * Error — «Не получилось загрузить» + «Обновить».
 */
enum class Player { Loader, Video, Frozen, Cover, CoverLoading, Error }

/**
 * RET-35. Пейвол, и пропала сеть. Одинаково для авторизованного и неавторизованного. Затемнён он только под шторкой.
 * Sheet — шторка «Продолжим, когда будет интернет».
 * Opening — приложение поворачивает экран в вертикаль и открывает пейвол, потом зовёт paywallReady.
 * Toast — зелёный тост на обычном пейволе. Ушёл — человек остаётся на пейволе.
 */
enum class PayStep { None, Sheet, Opening, Toast }

/** Время везде в миллисекундах от одних и тех же монотонных часов. */
class NetUi {

    companion object {
        const val WARN = 10_000L                     // жёлтый тост, от запуска
        const val HOME = 20_000L                     // сами поворачиваем на Главную
        const val FAIL = 30_000L                     // ошибка
        const val FAIL_AGAIN = 10_000L               // снова ошибка: после возврата сети, «Обновить», конца буфера
        const val SILENCE = 4_000L                   // просмотр: молчим после пропажи сети
        const val SUBTITLE = 7_000L                  // подпись меняется раз в 7 с
        const val RETRY = 1_500L                     // лоадер в кнопке «Обновить»

        // Зелёный полностью виден 2 с. Сверху — уход прежнего тоста 240 и появление 320 (прототип).
        const val GREEN = 2_000L + 240 + 320

        // Зелёный на пейволе: появление 320 и 2 с.
        const val PAY_TOAST = 320 + 2_000L

        const val HOME_SPEECH = "Открыта Главная"
    }

    private enum class Phase { Loading, Watching, OfflineStart, Failed }

    var place = Place.Resume; private set
    var online = true; private set
    var hasCache = true; private set
    var toast: Toast? = null; private set            // что сейчас с сетью, даже если тост скрыт
    var toastId = 0; private set                     // новый номер — новый тост; жёлтый → красный номер не меняет
    var subtitleIndex = 0; private set
    var shakes = 0; private set
    var retryBusy = false; private set
    var paywallOpen = false; private set             // меняется и сам: приложение открывает и закрывает пейвол по этому значению
    var payStep = PayStep.None; private set
    var payToast: Toast? = null; private set         // зелёный на пейволе

    private var phase = Phase.Loading
    private var warnAt: Long? = null
    private var homeAt: Long? = null
    private var failAt: Long? = null
    private var greenUntil: Long? = null
    private var retryAt: Long? = null
    private var lostAt: Long? = null                 // просмотр: когда пропала сеть
    private var frozen = false                       // просмотр: буфер кончился
    private var slowSince: Long? = null              // круг подписей идёт с первого показа жёлтого
    private var errorToast = Toast.Failed
    private var coverBehind = false                  // сеть вернулась, человек на Главной: под лоадером обложка
    private var started = false                      // видео уже играло: обложку под лоадер не ставим
    private var wantsToPay = false                   // нажал кнопку пейвола без сети и «Хорошо». Только в памяти: после перезапуска забыто
    private var appActive = true
    private var homeVisible = true
    private var payToastEnd: Long? = null
    private var controlsOpen = false
    private var lastSpoken: Toast? = null
    private var slowSpoken = false
    private val speech = mutableListOf<String>()

    // Что показывать

    /** Поверх пейвола и при открытых контролах тоста нет, а отсчёт идёт. */
    val visibleToast: Toast? get() = if (paywallOpen || controlsOpen) null else toast

    val player: Player
        get() = when (phase) {
            Phase.Loading -> if (coverBehind) Player.CoverLoading else Player.Loader
            Phase.Watching -> if (frozen) Player.Frozen else Player.Video
            Phase.OfflineStart -> if (hasCache) Player.Cover else Player.Loader   // без кэша открыт экран NoCache, плеера нет
            Phase.Failed -> Player.Error
        }

    /** Счётчик «Бесплатно» стоит, пока видео стоит. */
    val freeCounterRuns: Boolean get() = player == Player.Video

    // События

    /**
     * Вызывать один раз на запуск, на новом объекте.
     * resume: есть что продолжать. Нет — сразу Главная.
     * hasCache: сохранены плитки, название и обложка последнего просмотренного. Передавать и при запуске с сетью.
     */
    fun launch(now: Long, online: Boolean, hasCache: Boolean, resume: Boolean) {
        this.online = online
        this.hasCache = hasCache
        if (online) {
            place = if (resume) Place.Resume else Place.Home
            startLoading(now, WARN, FAIL)
            homeAt = if (resume) now + HOME else null
        } else {                                     // есть кэш — Главная и красный тост, нет — отдельный экран без тоста
            place = if (hasCache) Place.Home else Place.NoCache
            phase = Phase.OfflineStart
            errorToast = Toast.Offline
        }
        tick(now)
    }

    /** isOnline — запросы проходят. Подключённый Wi‑Fi без интернета — это false. */
    fun network(now: Long, isOnline: Boolean) {
        tick(now)
        if (isOnline == online) return
        online = isOnline
        if (!isOnline) {
            greenUntil = null
            if (phase == Phase.Watching) lostAt = now    // при загрузке часы не трогаем
            endPayToast()
        } else {
            // Тоста не было — молчим. Исключение: экран «кэша нет».
            // Человек хотел подключиться: зелёный увидит на пейволе, сразу или когда вернётся на Главную.
            val sayBack = !wantsToPay && (toast != null || place == Place.NoCache)
            retryAt = null
            retryBusy = false
            when (phase) {
                Phase.Loading -> {
                    showCover()
                    if (now < (warnAt ?: now)) slowSince = null      // жёлтый вызвали тапом раньше 10 с
                }
                Phase.Watching -> {
                    lostAt = null
                    if (!frozen) slowSince = null
                }
                Phase.OfflineStart -> {              // 10 и 30 с считаем от возврата сети
                    place = Place.Home
                    showCover()
                    startLoading(now, WARN, FAIL)
                }
                Phase.Failed -> {
                    showCover()
                    startLoading(now, 0, FAIL_AGAIN)
                }
            }
            resumePay()
            // Под пейволом и контролами зелёный не показываем и потом не догоняем.
            if (sayBack && !paywallOpen && !controlsOpen) greenUntil = now + GREEN
        }
        tick(now)
    }

    /** Видео готово играть: после загрузки или после конца буфера. */
    fun videoReady(now: Long) {
        tick(now)
        phase = Phase.Watching
        frozen = false
        coverBehind = false
        started = true
        warnAt = null
        homeAt = null
        failAt = null
        retryAt = null
        retryBusy = false
        if (online) {
            lostAt = null
            slowSince = null
        } else if (lostAt == null) {
            lostAt = now
        }
        tick(now)
    }

    /** Буфер кончился, видео замерло. */
    fun bufferEmpty(now: Long) {
        tick(now)
        if (phase != Phase.Watching || frozen) return
        frozen = true
        failAt = now + FAIL_AGAIN
        tick(now)
    }

    /** false — приложение ушло в фон (ProcessLifecycleOwner, ON_STOP). Окно оплаты поверх приложения это не фон. */
    fun app(now: Long, active: Boolean) {
        tick(now)
        appActive = active
        comeOrGo(now)
    }

    /** false — открыт другой экран. Пейвол поверх Главной — это всё ещё Главная. */
    fun home(now: Long, visible: Boolean) {
        tick(now)
        homeVisible = visible
        comeOrGo(now)
    }

    /** «Обновить». Тост не дёргает. */
    fun retry(now: Long) {
        tick(now)
        if (player != Player.Error && place != Place.NoCache || retryBusy) return
        retryBusy = true
        retryAt = now + RETRY
    }

    /**
     * Тап без сети по тому, что ведёт на другой экран. true — перехода нет, тост дёрнулся.
     * Канал в контролах горизонтального плеера: сначала закрыть контролы, потом вызвать это.
     */
    fun blockedTap(now: Long): Boolean {
        tick(now)
        if (online) return false
        if (toast == null) slowSince = slowSince ?: now  // тоста ещё нет: сразу появляется жёлтый
        tick(now)
        shakes++
        visibleToast?.let {
            speech.clear()
            speech += it.spoken
        }
        return true
    }

    /** Человек сам открыл пейвол или закрыл его крестиком. Шторку закрывает sheetClosed. */
    fun paywall(now: Long, open: Boolean) {
        paywallOpen = open
        if (open) {
            greenUntil = null
        } else {
            payStep = PayStep.None
            payToast = null
            payToastEnd = null
        }
        tick(now)
    }

    /**
     * Нажали кнопку пейвола. true — сеть есть, хоть и медленная: тост ушёл, открыть следующий экран.
     * Авторизован — оплата, не авторизован — вход. false — выехала шторка.
     */
    fun payTap(now: Long): Boolean {
        tick(now)
        if (online) {
            payStep = PayStep.None
            payToast = null
            payToastEnd = null
            return true
        }
        if (paywallOpen) payStep = PayStep.Sheet
        return false
    }

    /** «Хорошо», смахнули шторку вниз или жест «назад»: закрываются и шторка, и пейвол. Тап по затемнению сюда не ведёт. */
    fun sheetClosed(now: Long) {
        if (payStep != PayStep.Sheet) return
        payStep = PayStep.None
        paywallOpen = false
        wantsToPay = true
        tick(now)
    }

    /** После payStep == Opening: экран в вертикали, пейвол открыт, шторки уже нет. */
    fun paywallReady(now: Long) {
        if (payStep != PayStep.Opening) return
        if (!online || !canResumePay()) {            // пока открывался, сеть пропала или приложение свернули: пейвол остаётся, тоста нет
            payStep = PayStep.None
            tick(now)
            return
        }
        payStep = PayStep.Toast
        payToast = Toast.Back
        payToastEnd = now + PAY_TOAST
        speech += Toast.Back.spoken
        tick(now)
    }

    /** Контролы горизонтального плеера. В вертикали всегда false. */
    fun controls(now: Long, open: Boolean) {
        controlsOpen = open
        if (open) greenUntil = null
        tick(now)
    }

    /** Вызывать по часам, хватает раза в 100 мс. */
    fun tick(now: Long) {
        if (now >= (retryAt ?: Long.MAX_VALUE)) {
            retryAt = null
            retryBusy = false
            if (online) {
                startLoading(now, 0, FAIL_AGAIN)
            } else {
                errorToast = Toast.StillOffline      // на экране «кэша нет» тоста нет, просто возвращается «Обновить»
            }
        }
        if (now >= (greenUntil ?: Long.MAX_VALUE)) greenUntil = null
        if (now >= (homeAt ?: Long.MAX_VALUE)) {
            homeAt = null
            place = Place.Home
            speech += HOME_SPEECH
        }
        // Если срок ошибки пришёлся на зелёный, ошибка появляется сразу после него (прототип).
        if (now >= (failAt ?: Long.MAX_VALUE) && greenUntil == null) {
            failAt = null
            warnAt = null
            lostAt = null
            frozen = false
            phase = Phase.Failed
            errorToast = if (online) Toast.Failed else Toast.Offline
        }
        if (now >= (payToastEnd ?: Long.MAX_VALUE)) endPayToast()
        update(now)
    }

    fun takeSpeech(): List<String> = speech.toList().also { speech.clear() }

    // Внутреннее

    /**
     * Обложка под лоадером: сеть вернулась, человек на Главной, видео ещё ни разу не пошло. Обложки нет — лоадер на чёрном.
     * Держится, пока видео не пойдёт, в том числе после ошибки и «Обновить».
     */
    private fun showCover() {
        if (place == Place.Home && !started) coverBehind = hasCache
    }

    private fun canResumePay(): Boolean {
        return appActive && homeVisible
    }

    /** Человек вернулся в приложение или на Главную, либо ушёл. */
    private fun comeOrGo(now: Long) {
        if (!canResumePay()) {
            endPayToast()                            // свернули, пока виден тост: второй раз его не показываем
        } else if (online) {
            resumePay()
        }
        tick(now)
    }

    /**
     * Сеть есть, и человек на месте: сами открываем пейвол, один раз на одно «Хорошо».
     * Была открыта шторка — она закрывается, пейвол уже на месте.
     */
    private fun resumePay() {
        if (!canResumePay() || !wantsToPay && payStep != PayStep.Sheet) return
        wantsToPay = false
        paywallOpen = true
        payStep = PayStep.Opening
    }

    /** Тост ушёл сам, снова пропала сеть или приложение свернули. Пейвол остаётся, намерение не запоминаем. */
    private fun endPayToast() {
        if (payStep != PayStep.Toast) return
        payStep = PayStep.None
        payToast = null
        payToastEnd = null
    }

    private fun startLoading(now: Long, warn: Long, fail: Long) {
        phase = Phase.Loading
        warnAt = now + warn
        failAt = now + fail
        slowSince = null
    }

    private fun update(now: Long) {
        val next: Toast? = if (greenUntil != null) Toast.Back else when (phase) {
            Phase.OfflineStart, Phase.Failed -> if (place == Place.NoCache) null else errorToast
            Phase.Loading -> if (slowSince != null || now >= (warnAt ?: Long.MAX_VALUE)) Toast.Slow else null
            Phase.Watching -> {
                val lost = lostAt?.let { now >= it + SILENCE } ?: false
                if (slowSince != null || lost || (frozen && online)) Toast.Slow else null
            }
        }
        if (next == Toast.Slow) {
            val since = slowSince ?: now
            slowSince = since
            subtitleIndex = ((now - since) / SUBTITLE).toInt() % Toast.Slow.subtitles.size
        } else {
            subtitleIndex = 0
        }
        if (next != toast) {
            val sameToast = toast == Toast.Slow && next?.isRed == true
            if (!sameToast) toastId++
            toast = next
        }
        // Озвучка: заголовок и первая подпись один раз, смену подписей не читаем.
        if (toast == null) {
            lastSpoken = null
            slowSpoken = false
        }
        val shown = visibleToast
        if (shown != null && shown != lastSpoken) {
            if (!(shown == Toast.Slow && slowSpoken)) speech += shown.spoken
            if (shown == Toast.Slow) slowSpoken = true
            lastSpoken = shown
        }
    }
}

// endregion

// region 2. Обёртка для Compose

/** Держать во ViewModel, чтобы поворот телефона ничего не сбрасывал. */
class NetUiHolder {
    val ui = NetUi()
    var frame by mutableIntStateOf(0)                // растёт после каждого события, по нему перерисовываемся
        private set
    var onSpeech: (String) -> Unit = {}

    /** Все события идут сюда: holder.send { network(it, isOnline = false) } */
    fun send(event: NetUi.(Long) -> Unit) {
        ui.event(SystemClock.elapsedRealtime())
        ui.takeSpeech().forEach { onSpeech(it) }
        frame++
    }
}

@Composable
fun NetUiClock(holder: NetUiHolder) {
    val view: View = LocalView.current
    LaunchedEffect(holder, view) {
        @Suppress("DEPRECATION")                     // в новых версиях Android можно перейти на liveRegion
        holder.onSpeech = { view.announceForAccessibility(it) }
        while (true) {
            delay(100)
            holder.send { tick(it) }
        }
    }
}

// endregion

// region 3. Тост

/** Что рисуем. id один и тот же, когда жёлтый становится красным. */
data class ToastUi(val id: Int, val toast: Toast, val subtitleIndex: Int, val shakes: Int)

/** Снизу по центру, поверх экрана, но под пейволом. На пейволе тост рисует PaywallNetwork. Экран рисуется от края до края. */
@Composable
fun NetworkToastHost(holder: NetUiHolder, modifier: Modifier = Modifier) {
    holder.frame                                     // подписка на изменения
    val ui = holder.ui
    val shown = ui.visibleToast?.let { ToastUi(ui.toastId, it, ui.subtitleIndex, ui.shakes) }
    val reduceMotion = rememberReduceMotion()
    val shift = with(LocalDensity.current) { 24.dp.roundToPx() }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val width = if (landscape) 320.dp else min(maxWidth - 32.dp, 360.dp)
        AnimatedContent(
            targetState = shown,
            contentKey = { it?.id },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (landscape) 24.dp else 32.dp),
            contentAlignment = Alignment.BottomCenter,
            transitionSpec = {
                // Уход 240 мс — спека. Появление 320 мс, сдвиг 24 и пауза на уход прежнего — прототип.
                val wait = if (initialState != null) 240 else 0
                var enter = fadeIn(tween(320, wait, LinearOutSlowInEasing))
                var exit = fadeOut(tween(240, 0, FastOutLinearInEasing))
                if (!reduceMotion) {
                    enter += slideInVertically(tween(320, wait, LinearOutSlowInEasing)) { shift }
                    exit += slideOutVertically(tween(240, 0, FastOutLinearInEasing)) { shift }
                }
                enter togetherWith exit using SizeTransform(clip = false) { _, _ -> tween(0) }
            },
            label = "toast",
        ) { state ->
            if (state != null) NetworkToast(state, reduceMotion, Modifier.width(width))
        }
    }
}

@Composable
fun NetworkToast(state: ToastUi, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val toast = state.toast
    val subtitle = toast.subtitles.getOrNull(state.subtitleIndex)
    val tint by animateColorAsState(toast.tint, tween(350, easing = LinearOutSlowInEasing), label = "tint")   // жёлтый → красный

    // Дёргание: один раз, 300 мс, 8 dp. Ключевые точки — прототип.
    val shake = remember { Animatable(0f) }
    var shaken by remember { mutableIntStateOf(state.shakes) }
    LaunchedEffect(state.shakes) {
        if (state.shakes == shaken) return@LaunchedEffect
        shaken = state.shakes
        if (reduceMotion) return@LaunchedEffect
        shake.snapTo(0f)
        shake.animateTo(0f, keyframes {
            durationMillis = 300
            -8f at 60
            7f at 120
            -5f at 180
            3f at 240
        })
    }

    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .offset { IntOffset(shake.value.dp.toPx().roundToInt(), 0) }
            .height(if (subtitle == null) 56.dp else 58.dp)                 // зелёный однострочный — 56
            .background(Color(0xCC101313), shape)
            .border(1.dp, Brush.verticalGradient(listOf(tint, Color(0xFF2C3132))), shape)
            .padding(horizontal = 16.dp)
            .clearAndSetSemantics { contentDescription = toast.spoken },    // смену подписей не читаем
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crossfade(toast.icon, Modifier.size(36.dp), tween(350), label = "icon") {
            Image(painterResource(it), contentDescription = null, Modifier.size(36.dp))
        }
        Column(Modifier.weight(1f)) {                                       // ширина от подписи не зависит
            SwapLine(toast.title, reduceMotion, Modifier.height(24.dp)) {
                Title(it, shimmer = toast == Toast.Slow && !reduceMotion)
            }
            if (subtitle != null) {
                SwapLine(subtitle, reduceMotion, Modifier.height(14.dp)) { BasicText(it, style = SubtitleStyle, maxLines = 1) }
            }
        }
    }
}

/** Смена строки: старая уходит вверх на 6 dp за 250 мс, новая выезжает снизу за 350 мс, на 100 мс позже. */
@Composable
private fun SwapLine(text: String, reduceMotion: Boolean, modifier: Modifier, line: @Composable (String) -> Unit) {
    val shift = with(LocalDensity.current) { 6.dp.roundToPx() }
    AnimatedContent(
        targetState = text,
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart,
        transitionSpec = {
            var enter = fadeIn(tween(350, 100, LinearOutSlowInEasing))
            var exit = fadeOut(tween(250, 0, FastOutLinearInEasing))
            if (!reduceMotion) {
                enter += slideInVertically(tween(350, 100, LinearOutSlowInEasing)) { shift }
                exit += slideOutVertically(tween(250, 0, FastOutLinearInEasing)) { -shift }
            }
            enter togetherWith exit using SizeTransform(clip = false)
        },
        label = "line",
    ) { value ->
        // Лёгкий blur уходящей строки, 1,5 — прототип. Работает с Android 12, раньше просто не виден.
        val blur by transition.animateFloat({ tween(250, 0, FastOutLinearInEasing) }, label = "blur") {
            if (it == EnterExitState.PostExit && !reduceMotion) 1.5f else 0f
        }
        Box(if (blur > 0f) Modifier.blur(blur.dp) else Modifier) { line(value) }
    }
}

/** Белый заголовок, по нему идёт серая волна. Круг 1,6 с — прототип. */
@Composable
private fun Title(text: String, shimmer: Boolean) {
    if (!shimmer) {
        BasicText(text, style = TitleStyle, maxLines = 1)
        return
    }
    val wave = rememberInfiniteTransition(label = "wave")
    val p by wave.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "p")
    val w = with(LocalDensity.current) { 160.dp.toPx() }                    // примерная ширина заголовка
    val x = (-0.4f + 1.8f * p) * w                                          // волна входит слева и целиком уходит вправо
    val brush = Brush.linearGradient(
        listOf(TitleWhite, TitleWhite.copy(alpha = 0.45f), TitleWhite),
        start = Offset(x - 0.4f * w, 0f),
        end = Offset(x + 0.4f * w, 0f),
    )
    BasicText(text, style = TitleStyle.merge(TextStyle(brush = brush)), maxLines = 1)
}

// endregion

// region 4. Пейвол, и пропала сеть

/**
 * Обернуть пейвол: PaywallNetwork(holder) { PaywallScreen() }
 *
 * Приложение само:
 * - открывает и закрывает пейвол по ui.paywallOpen;
 * - при payStep == Opening поворачивает экран в вертикаль, открывает пейвол и зовёт paywallReady;
 * - по кнопке пейвола зовёт payTap: вернулось true — открывает оплату авторизованному, вход неавторизованному;
 * - зовёт app(active), когда уходит в фон и возвращается, и home(visible), когда открывает другой экран и возвращается на Главную.
 */
@Composable
fun PaywallNetwork(holder: NetUiHolder, modifier: Modifier = Modifier, paywall: @Composable () -> Unit) {
    holder.frame                                     // подписка на изменения
    val sheet = holder.ui.payStep == PayStep.Sheet
    val reduceMotion = rememberReduceMotion()
    val dim by animateFloatAsState(if (sheet) 0.65f else 0f, tween(380), label = "dim")       // прототип
    val blur by animateDpAsState(if (sheet) 7.dp else 0.dp, tween(380), label = "paywallBlur")   // с Android 12
    val toastShift = with(LocalDensity.current) { 24.dp.roundToPx() }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val toastWidth = min(maxWidth - 32.dp, 360.dp)
        Box(
            Modifier.fillMaxSize().blur(blur)
                .then(if (sheet) Modifier.clearAndSetSemantics { } else Modifier),
        ) { paywall() }
        if (sheet) {
            // Тап по затемнению ничего не закрывает и не проходит на пейвол.
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            })
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
        AnimatedVisibility(
            visible = sheet,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (reduceMotion) fadeIn(tween(240)) else slideInVertically(tween(520, easing = LinearOutSlowInEasing)) { it },
            exit = if (reduceMotion) fadeOut(tween(240)) else slideOutVertically(tween(380, easing = FastOutLinearInEasing)) { it },
        ) {
            PaywallOfflineSheet(onClose = { holder.send { sheetClosed(it) } })
        }
        AnimatedVisibility(
            visible = holder.ui.payToast != null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp),
            enter = fadeIn(tween(320, 0, LinearOutSlowInEasing)) +
                slideInVertically(tween(320, 0, LinearOutSlowInEasing)) { if (reduceMotion) 0 else toastShift },
            exit = fadeOut(tween(240, 0, FastOutLinearInEasing)) +
                slideOutVertically(tween(240, 0, FastOutLinearInEasing)) { if (reduceMotion) 0 else toastShift },
        ) {
            // Лежит на кнопке пейвола. Своих нажатий у тоста нет, поэтому они проходят на кнопку.
            NetworkToast(ToastUi(0, Toast.Back, 0, 0), reduceMotion, Modifier.width(toastWidth))
        }
    }
}

/** New UNIVERSAL login sheet, state=1st step. 272 в высоту вместе с нижним системным отступом. */
@Composable
fun PaywallOfflineSheet(onClose: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onClose)                                           // «назад» — как «Хорошо»
    var drag by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 100.dp.toPx() }            // прототип: 100 dp или быстрый рывок
    val fling = with(LocalDensity.current) { 500.dp.toPx() }
    val title = remember { FocusRequester() }
    LaunchedEffect(Unit) { title.requestFocus() }

    Box(
        modifier
            .fillMaxWidth()
            .height(272.dp)
            .offset { IntOffset(0, drag.roundToInt()) }
            .draggable(
                state = rememberDraggableState { drag = (drag + it).coerceAtLeast(0f) },
                orientation = Orientation.Vertical,
                onDragStopped = { velocity ->
                    if (drag > threshold || velocity > fling) {
                        onClose()
                    } else {
                        scope.launch { Animatable(drag).animateTo(0f, tween(200)) { drag = value } }
                    }
                },
            )
            .clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
            .background(Color(0xFF101313))
            .semantics { paneTitle = "Продолжим, когда будет интернет" },
    ) {
        // Слой Back из компонента, имя ресурса условное.
        Image(painterResource(R.drawable.sheet_back), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Box(
            Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(48.dp, 4.dp)
                .background(Color(0x66FFFFFF), RoundedCornerShape(100.dp)),
        )
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 36.dp)) {
            BasicText(
                "Продолжим,\nкогда будет интернет",
                Modifier.fillMaxWidth().height(60.dp).focusRequester(title).focusable().semantics { heading() },
                style = SheetTitleStyle,
            )
            Spacer(Modifier.height(18.dp))
            BasicText("Как только интернет вернётся,\nпокажем следующий экран", Modifier.fillMaxWidth().height(38.dp), style = SheetTextStyle)
            Spacer(Modifier.height(34.dp))
            Box(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(100.dp)).background(Color(0xFF00C7B2))
                    .clickable(role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                BasicText("Хорошо", style = SheetButtonStyle)
            }
        }
    }
}

// endregion

// region 5. Общее

/**
 * «Удалить анимации» ставит масштаб анимаций 0. Compose при этом сам доводит tween до конца мгновенно,
 * поэтому вместо crossfade будет смена без перехода, пока не задать свой MotionDurationScale.
 */
@Composable
private fun rememberReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

// Цвета — прототип, в приложении взять токены Mobile Lib. Шрифт — Cera Pro из приложения.
private val Cera: FontFamily = FontFamily.Default
private val TitleWhite = Color(0xFFF4F0EF)
private val TitleStyle = TextStyle(color = TitleWhite, fontSize = 16.sp, lineHeight = 24.sp, fontFamily = Cera, fontWeight = FontWeight.Bold)
private val SubtitleStyle = TextStyle(color = Color(0xFFD3D3D3), fontSize = 12.sp, lineHeight = 14.sp, fontFamily = Cera, fontWeight = FontWeight.Medium)
private val SheetTitleStyle = TextStyle(color = TitleWhite, fontSize = 24.sp, lineHeight = 30.sp, fontFamily = Cera, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
private val SheetTextStyle = TextStyle(color = Color(0xFFD3D3D3), fontSize = 16.sp, lineHeight = 19.2.sp, letterSpacing = (-0.32).sp, fontFamily = Cera, textAlign = TextAlign.Center)
private val SheetButtonStyle = TextStyle(color = Color(0xFF101313), fontSize = 16.sp, lineHeight = 20.sp, fontFamily = Cera, fontWeight = FontWeight.Bold)

private val Toast.tint: Color
    get() = when (this) {
        Toast.Slow -> Color(0xFFEED34B)
        Toast.Back -> Color(0xFF4BEE6F)
        else -> Color(0xFFF24B56)
    }

// Icons glowing из Mobile Lib, имена ресурсов условные.
@get:DrawableRes
private val Toast.icon: Int
    get() = when (this) {
        Toast.Slow -> R.drawable.toast_warning
        Toast.Back -> R.drawable.toast_checkmark
        else -> R.drawable.toast_cross
    }

// endregion
