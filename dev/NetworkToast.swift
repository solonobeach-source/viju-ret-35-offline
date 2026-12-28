// RET-35. Долгая загрузка и без сети: таймер состояний, тост и шторка на пейволе. SwiftUI, iOS 16+.
//
// ЭТО ПРИМЕР. В приложении не запускался. Что проверено, написано на странице рядом.
// Значения взяты из спеки (spec.md). Чего в спеке нет, взято из прототипа и помечено «прототип».
//
// 1. NetUI       — таймер состояний без интерфейса: события на входе, что показать на выходе.
// 2. NetUIModel  — обёртка для SwiftUI: часы и озвучка.
// 3. NetworkToast, NetworkToastHost — сам тост и его место на экране.
// 4. PaywallNetwork, PaywallOfflineSheet — шторка и тост на пейволе.

import SwiftUI
import UIKit

// MARK: - 1. Таймер состояний

struct NetUI {

    enum T {                                    // секунды
        static let warn = 10.0                  // жёлтый тост, от запуска
        static let home = 20.0                  // сами поворачиваем на Главную
        static let fail = 30.0                  // ошибка
        static let failAgain = 10.0             // снова ошибка: после возврата сети, «Обновить», конца буфера
        static let silence = 4.0                // просмотр: молчим после пропажи сети
        static let subtitle = 7.0               // подпись меняется раз в 7 с
        static let retry = 1.5                  // лоадер в кнопке «Обновить»
        // Зелёный полностью виден 2 с. Сверху — уход прежнего тоста 0,24 и появление 0,32 (прототип).
        static let green = 2.0 + 0.24 + 0.32
        // Зелёный на пейволе: появление 0,32 и 2 с.
        static let payToast = 0.32 + 2.0
    }

    enum Toast: Equatable {
        case slow, failed, offline, stillOffline, back

        var title: String {
            switch self {
            case .slow:         return "Интернет медленный"
            case .failed:       return "Не получилось загрузить"
            case .offline:      return "Интернет куда-то пропал"
            case .stillOffline: return "Интернета всё ещё нет"
            case .back:         return "Интернет вернулся"
            }
        }
        /// У зелёного подписи нет, он однострочный.
        var subtitles: [String] {
            switch self {
            case .slow:         return ["Загружаем, держись рядом", "Ловим сигнал получше", "Попробуй переключить сеть"]
            case .failed:       return ["Попробуй ещё раз или переключи сеть"]
            case .offline:      return ["Проверь Wi‑Fi или мобильную сеть"]
            case .stillOffline: return ["Попробуй чуть позже"]
            case .back:         return []
            }
        }
        var isRed: Bool { self == .failed || self == .offline || self == .stillOffline }
        var spoken: String { ([title] + subtitles.prefix(1)).joined(separator: ". ") }
    }

    enum Place {
        case resume                             // сплеш и «Возвращаемся к каналу»
        case home
        case noCache                            // отдельный экран: сети нет, показать нечего. Плеера и тоста на нём нет
    }

    enum Player: Equatable {
        case loader                             // лоадер vijuTV
        case video
        case frozen                             // кадр замер, затемнение 62 %, лоадер vijuTV
        case cover                              // без сети: обложка и название последнего просмотренного
        case coverLoading                       // сеть вернулась: та же обложка, затемнение 62 %, лоадер vijuTV поверх
        case error                              // «Не получилось загрузить» + «Обновить»
    }

    /// RET-35. Пейвол, и пропала сеть. Одинаково для авторизованного и неавторизованного. Затемнён он только под шторкой.
    enum PayStep {
        case none
        case sheet                              // шторка «Продолжим, когда будет интернет»
        case opening                            // приложение поворачивает экран в вертикаль и открывает пейвол, потом зовёт paywallReady
        case toast                              // зелёный тост на обычном пейволе. Ушёл — человек остаётся на пейволе
    }

    private enum Phase { case loading, watching, offlineStart, failed }

    private(set) var place = Place.resume
    private(set) var online = true
    private(set) var hasCache = true
    private(set) var toast: Toast?              // что сейчас с сетью, даже если тост скрыт
    private(set) var toastID = 0                // новый номер — новый тост; жёлтый → красный номер не меняет
    private(set) var subtitleIndex = 0
    private(set) var shakes = 0
    private(set) var retryBusy = false
    private(set) var paywallOpen = false        // меняется и сам: приложение открывает и закрывает пейвол по этому значению
    private(set) var payStep = PayStep.none
    private(set) var payToast: Toast?           // зелёный на пейволе
    private(set) var speech: [String] = []      // забирает обёртка

    private var phase = Phase.loading
    private var warnAt: Double?
    private var homeAt: Double?
    private var failAt: Double?
    private var greenUntil: Double?
    private var retryAt: Double?
    private var lostAt: Double?                 // просмотр: когда пропала сеть
    private var frozen = false                  // просмотр: буфер кончился
    private var slowSince: Double?              // круг подписей идёт с первого показа жёлтого
    private var errorToast = Toast.failed
    private var coverBehind = false             // сеть вернулась, человек на Главной: под лоадером обложка
    private var started = false                 // видео уже играло: обложку под лоадер не ставим
    private var wantsToPay = false              // нажал кнопку пейвола без сети и «Хорошо». Только в памяти: после перезапуска забыто
    private var appActive = true
    private var homeVisible = true
    private var payToastEnd: Double?
    private var controlsOpen = false
    private var lastSpoken: Toast?
    private var slowSpoken = false

    // Что показывать

    /// Поверх пейвола и при открытых контролах тоста нет, а отсчёт идёт.
    var visibleToast: Toast? { paywallOpen || controlsOpen ? nil : toast }

    var player: Player {
        switch phase {
        case .loading:      return coverBehind ? .coverLoading : .loader
        case .watching:     return frozen ? .frozen : .video
        case .offlineStart: return hasCache ? .cover : .loader   // без кэша открыт экран noCache, плеера нет
        case .failed:       return .error
        }
    }
    /// Счётчик «Бесплатно» стоит, пока видео стоит.
    var freeCounterRuns: Bool { player == .video }

    // События

    /// resume: есть что продолжать. Нет — сразу Главная.
    /// hasCache: сохранены плитки, название и обложка последнего просмотренного. Передавать и при запуске с сетью.
    mutating func launch(at now: Double, online: Bool, hasCache: Bool, resume: Bool) {
        self = NetUI()
        self.online = online
        self.hasCache = hasCache
        if online {
            place = resume ? .resume : .home
            startLoading(at: now, warn: T.warn, fail: T.fail)
            homeAt = resume ? now + T.home : nil
        } else {                                // есть кэш — Главная и красный тост, нет — отдельный экран без тоста
            place = hasCache ? .home : .noCache
            phase = .offlineStart
            errorToast = .offline
        }
        tick(at: now)
    }

    /// online — запросы проходят. Подключённый Wi‑Fi без интернета — это false.
    mutating func network(online isOnline: Bool, at now: Double) {
        tick(at: now)
        guard isOnline != online else { return }
        online = isOnline
        if !isOnline {
            greenUntil = nil
            if phase == .watching { lostAt = now }   // при загрузке часы не трогаем
            endPayToast()
        } else {
            // Тоста не было — молчим. Исключение: экран «кэша нет».
            // Человек хотел подключиться: зелёный увидит на пейволе, сразу или когда вернётся на Главную.
            let sayBack = !wantsToPay && (toast != nil || place == .noCache)
            retryAt = nil; retryBusy = false
            switch phase {
            case .loading:
                showCover()
                if now < warnAt ?? now { slowSince = nil }      // жёлтый вызвали тапом раньше 10 с
            case .watching:
                lostAt = nil
                if !frozen { slowSince = nil }
            case .offlineStart:                 // 10 и 30 с считаем от возврата сети
                place = .home
                showCover()
                startLoading(at: now, warn: T.warn, fail: T.fail)
            case .failed:
                showCover()
                startLoading(at: now, warn: 0, fail: T.failAgain)
            }
            resumePay()
            // Под пейволом и контролами зелёный не показываем и потом не догоняем.
            if sayBack && !paywallOpen && !controlsOpen { greenUntil = now + T.green }
        }
        tick(at: now)
    }

    /// Видео готово играть: после загрузки или после конца буфера.
    mutating func videoReady(at now: Double) {
        tick(at: now)
        phase = .watching
        frozen = false
        coverBehind = false
        started = true
        warnAt = nil; homeAt = nil; failAt = nil
        retryAt = nil; retryBusy = false
        if online { lostAt = nil; slowSince = nil } else if lostAt == nil { lostAt = now }
        tick(at: now)
    }

    /// Буфер кончился, видео замерло.
    mutating func bufferEmpty(at now: Double) {
        tick(at: now)
        guard phase == .watching, !frozen else { return }
        frozen = true
        failAt = now + T.failAgain
        tick(at: now)
    }

    /// false — приложение ушло в фон (scenePhase == .background). Системное окно оплаты это не фон.
    mutating func app(active: Bool, at now: Double) {
        tick(at: now)
        appActive = active
        comeOrGo(at: now)
    }

    /// false — открыт другой экран. Пейвол поверх Главной — это всё ещё Главная.
    mutating func home(visible: Bool, at now: Double) {
        tick(at: now)
        homeVisible = visible
        comeOrGo(at: now)
    }

    /// «Обновить». Тост не дёргает.
    mutating func retry(at now: Double) {
        tick(at: now)
        guard player == .error || place == .noCache, !retryBusy else { return }
        retryBusy = true
        retryAt = now + T.retry
    }

    /// Тап без сети по тому, что ведёт на другой экран. true — перехода нет, тост дёрнулся.
    /// Канал в контролах горизонтального плеера: сначала закрыть контролы, потом вызвать это.
    mutating func blockedTap(at now: Double) -> Bool {
        tick(at: now)
        guard !online else { return false }
        if toast == nil { slowSince = slowSince ?? now }   // тоста ещё нет: сразу появляется жёлтый
        tick(at: now)
        shakes += 1
        if let toast = visibleToast { speech = [toast.spoken] }
        return true
    }

    /// Человек сам открыл пейвол или закрыл его крестиком. Шторку закрывает sheetClosed.
    mutating func paywall(open: Bool, at now: Double) {
        paywallOpen = open
        if open {
            greenUntil = nil
        } else {
            payStep = .none; payToast = nil; payToastEnd = nil
        }
        tick(at: now)
    }

    /// Нажали кнопку пейвола. true — сеть есть, хоть и медленная: тост ушёл, открыть следующий экран.
    /// Авторизован — оплата, не авторизован — вход. false — выехала шторка.
    mutating func payTap(at now: Double) -> Bool {
        tick(at: now)
        if online {
            payStep = .none; payToast = nil; payToastEnd = nil
            return true
        }
        if paywallOpen { payStep = .sheet }
        return false
    }

    /// «Хорошо», смахнули шторку вниз или жест «назад»: закрываются и шторка, и пейвол. Тап по затемнению сюда не ведёт.
    mutating func sheetClosed(at now: Double) {
        guard payStep == .sheet else { return }
        payStep = .none
        paywallOpen = false
        wantsToPay = true
        tick(at: now)
    }

    /// После payStep == .opening: экран в вертикали, пейвол открыт, шторки уже нет.
    mutating func paywallReady(at now: Double) {
        guard payStep == .opening else { return }
        guard online && canResumePay else {     // пока открывался, сеть пропала или приложение свернули: пейвол остаётся, тоста нет
            payStep = .none
            return tick(at: now)
        }
        payStep = .toast
        payToast = .back
        payToastEnd = now + T.payToast
        speech.append(Toast.back.spoken)
        tick(at: now)
    }

    /// Контролы горизонтального плеера. В вертикали всегда false.
    mutating func controls(open: Bool, at now: Double) {
        controlsOpen = open
        if open { greenUntil = nil }
        tick(at: now)
    }

    /// Вызывать по часам, хватает раза в 100 мс.
    mutating func tick(at now: Double) {
        if let t = retryAt, now >= t {
            retryAt = nil; retryBusy = false
            if online {
                startLoading(at: now, warn: 0, fail: T.failAgain)
            } else {
                errorToast = .stillOffline      // на экране «кэша нет» тоста нет, просто возвращается «Обновить»
            }
        }
        if let t = greenUntil, now >= t { greenUntil = nil }
        if let t = homeAt, now >= t {
            homeAt = nil
            place = .home
            speech.append(NetUI.homeSpeech)
        }
        // Если срок ошибки пришёлся на зелёный, ошибка появляется сразу после него (прототип).
        if let t = failAt, now >= t, greenUntil == nil {
            failAt = nil; warnAt = nil; lostAt = nil
            frozen = false
            phase = .failed
            errorToast = online ? .failed : .offline
        }
        if let t = payToastEnd, now >= t { endPayToast() }
        update(at: now)
    }

    static let homeSpeech = "Открыта Главная"

    mutating func takeSpeech() -> [String] { defer { speech = [] }; return speech }

    // Внутреннее

    /// Обложка под лоадером: сеть вернулась, человек на Главной, видео ещё ни разу не пошло. Обложки нет — лоадер на чёрном.
    /// Держится, пока видео не пойдёт, в том числе после ошибки и «Обновить».
    private mutating func showCover() {
        if place == .home && !started { coverBehind = hasCache }
    }

    private var canResumePay: Bool { appActive && homeVisible }

    /// Человек вернулся в приложение или на Главную, либо ушёл.
    private mutating func comeOrGo(at now: Double) {
        if !canResumePay {
            endPayToast()                       // свернули, пока виден тост: второй раз его не показываем
        } else if online {
            resumePay()
        }
        tick(at: now)
    }

    /// Сеть есть, и человек на месте: сами открываем пейвол, один раз на одно «Хорошо».
    /// Была открыта шторка — она закрывается, пейвол уже на месте.
    private mutating func resumePay() {
        guard canResumePay, wantsToPay || payStep == .sheet else { return }
        wantsToPay = false
        paywallOpen = true
        payStep = .opening
    }

    /// Тост ушёл сам, снова пропала сеть или приложение свернули. Пейвол остаётся, намерение не запоминаем.
    private mutating func endPayToast() {
        guard payStep == .toast else { return }
        payStep = .none; payToast = nil; payToastEnd = nil
    }

    private mutating func startLoading(at now: Double, warn: Double, fail: Double) {
        phase = .loading
        warnAt = now + warn
        failAt = now + fail
        slowSince = nil
    }

    private mutating func update(at now: Double) {
        let next: Toast?
        if greenUntil != nil {
            next = .back
        } else {
            switch phase {
            case .offlineStart, .failed:
                next = place == .noCache ? nil : errorToast
            case .loading:
                next = slowSince != nil || now >= (warnAt ?? .infinity) ? .slow : nil
            case .watching:
                let lost = lostAt.map { now >= $0 + T.silence } ?? false
                next = slowSince != nil || lost || (frozen && online) ? .slow : nil
            }
        }
        if next == .slow {
            let since = slowSince ?? now
            slowSince = since
            subtitleIndex = Int((now - since) / T.subtitle) % Toast.slow.subtitles.count
        } else {
            subtitleIndex = 0
        }
        if next != toast {
            let sameToast = toast == .slow && next?.isRed == true
            if !sameToast { toastID += 1 }
            toast = next
        }
        // Озвучка: заголовок и первая подпись один раз, смену подписей не читаем.
        if toast == nil { lastSpoken = nil; slowSpoken = false }
        if let shown = visibleToast, shown != lastSpoken {
            if !(shown == .slow && slowSpoken) { speech.append(shown.spoken) }
            if shown == .slow { slowSpoken = true }
            lastSpoken = shown
        }
    }
}

// MARK: - 2. Обёртка для SwiftUI

@MainActor
final class NetUIModel: ObservableObject {
    @Published private(set) var ui = NetUI()
    private var ticker: Task<Void, Never>?

    /// Все события идут сюда: model.send { $0.network(online: false, at: $1) }
    func send(_ event: (inout NetUI, Double) -> Void) {
        event(&ui, ProcessInfo.processInfo.systemUptime)
        for text in ui.takeSpeech() { UIAccessibility.post(notification: .announcement, argument: text) }
    }

    func start(online: Bool, hasCache: Bool, resume: Bool) {
        send { $0.launch(at: $1, online: online, hasCache: hasCache, resume: resume) }
        ticker?.cancel()
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 100_000_000)
                self?.send { $0.tick(at: $1) }
            }
        }
    }

    deinit { ticker?.cancel() }
}

// MARK: - 3. Тост

/// Место тоста: снизу по центру, поверх экрана, но под пейволом. На пейволе тост рисует PaywallNetwork.
struct NetworkToastHost: View {
    let ui: NetUI
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        GeometryReader { geo in
            let landscape = geo.size.width > geo.size.height
            ZStack(alignment: .bottom) {
                Color.clear
                if let toast = ui.visibleToast {
                    NetworkToast(toast: toast, subtitleIndex: ui.subtitleIndex, shakes: ui.shakes)
                        .frame(width: landscape ? 320 : min(geo.size.width - 32, 360))
                        .padding(.bottom, landscape ? 24 : 32)      // от края экрана, не от safe area
                        .id(ui.toastID)
                        .transition(.toastSlide(reduceMotion: reduceMotion, delay: 0.24))
                }
            }
            .animation(.default, value: ui.toastID)
            .animation(.default, value: ui.visibleToast == nil)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)                                     // кнопок в тосте нет
    }
}

private extension AnyTransition {
    // Уход 240 мс — спека. Появление 320 мс, сдвиг 24 и пауза на уход прежнего — прототип.
    static func toastSlide(reduceMotion: Bool, delay: Double) -> AnyTransition {
        let shift: AnyTransition = reduceMotion ? .opacity : .opacity.combined(with: .offset(y: 24))
        return .asymmetric(
            insertion: shift.animation(.easeOut(duration: 0.32).delay(delay)),
            removal: shift.animation(.easeIn(duration: 0.24))
        )
    }
}

struct NetworkToast: View {
    let toast: NetUI.Toast
    let subtitleIndex: Int
    let shakes: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var subtitle: String? {
        toast.subtitles.isEmpty ? nil : toast.subtitles[subtitleIndex % toast.subtitles.count]
    }
    // Цвета — прототип, в приложении взять токены Mobile Lib.
    private var tint: Color {
        switch toast {
        case .slow: return Color(red: 0xEE / 255, green: 0xD3 / 255, blue: 0x4B / 255)
        case .back: return Color(red: 0x4B / 255, green: 0xEE / 255, blue: 0x6F / 255)
        default:    return Color(red: 0xF2 / 255, green: 0x4B / 255, blue: 0x56 / 255)
        }
    }
    private var icon: String {                                       // Icons glowing, имена ассетов условные
        switch toast {
        case .slow: return "toast_warning"
        case .back: return "toast_checkmark"
        default:    return "toast_cross"
        }
    }

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                Image(icon).resizable().scaledToFit()
                    .id(icon)
                    .transition(.opacity)
            }
            .frame(width: 36, height: 36)
            VStack(alignment: .leading, spacing: 0) {
                SwapLine(text: toast.title) { ShimmerTitle(text: $0, on: toast == .slow && !reduceMotion) }
                    .frame(height: 24)
                if let subtitle {
                    SwapLine(text: subtitle) {
                        Text($0).font(.custom("CeraPro-Medium", fixedSize: 12))
                            .foregroundColor(Color(white: 0xD3 / 255))
                    }
                    .frame(height: 14)
                }
            }
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)         // ширина от подписи не зависит
        }
        .padding(.horizontal, 16)
        .frame(height: subtitle == nil ? 56 : 58)                    // зелёный однострочный — 56
        .background(RoundedRectangle(cornerRadius: 20, style: .continuous)
            .fill(Color(red: 16 / 255, green: 19 / 255, blue: 19 / 255).opacity(0.8)))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous)
            .strokeBorder(LinearGradient(colors: [tint, Color(red: 0x2C / 255, green: 0x31 / 255, blue: 0x32 / 255)],
                                         startPoint: .top, endPoint: .bottom), lineWidth: 1))
        .animation(.easeOut(duration: 0.35), value: toast)           // жёлтый → красный, 350 мс
        .modifier(Shake(progress: reduceMotion ? 0 : CGFloat(shakes)))
        .animation(reduceMotion ? nil : .linear(duration: 0.3), value: shakes)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(toast.spoken)                            // без текущей подписи: её смену не читаем
    }
}

/// Смена строки: старая уходит вверх на 6 pt за 250 мс, новая выезжает снизу за 350 мс, на 100 мс позже.
private struct SwapLine<Content: View>: View {
    let text: String
    @ViewBuilder let content: (String) -> Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack(alignment: .leading) {
            content(text).id(text).transition(swap)
        }
        .animation(.default, value: text)
    }

    private var swap: AnyTransition {
        let old = AnyTransition.modifier(active: SwapState(y: reduceMotion ? 0 : -6, blur: reduceMotion ? 0 : 1.5, opacity: 0),
                                         identity: SwapState(y: 0, blur: 0, opacity: 1))
        let new = AnyTransition.modifier(active: SwapState(y: reduceMotion ? 0 : 6, blur: 0, opacity: 0),
                                         identity: SwapState(y: 0, blur: 0, opacity: 1))
        return .asymmetric(insertion: new.animation(.easeOut(duration: 0.35).delay(0.1)),
                           removal: old.animation(.easeIn(duration: 0.25)))
    }
}

private struct SwapState: ViewModifier {
    let y: CGFloat, blur: CGFloat, opacity: Double                   // blur 1,5 — прототип
    func body(content: Content) -> some View { content.offset(y: y).blur(radius: blur).opacity(opacity) }
}

/// Белый заголовок, по нему идёт серая волна. Круг 1,6 с — прототип.
private struct ShimmerTitle: View {
    let text: String
    let on: Bool
    private let white = Color(red: 0xF4 / 255, green: 0xF0 / 255, blue: 0xEF / 255)

    var body: some View {
        let title = Text(text).font(.custom("CeraPro-Bold", fixedSize: 16))
        if on {
            TimelineView(.animation) { context in
                let p = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.6) / 1.6
                let x = -0.4 + 1.8 * p                                // волна входит слева и целиком уходит вправо
                title.foregroundStyle(LinearGradient(colors: [white, white.opacity(0.45), white],
                                                     startPoint: UnitPoint(x: x - 0.4, y: 0.5),
                                                     endPoint: UnitPoint(x: x + 0.4, y: 0.5)))
            }
        } else {
            title.foregroundColor(white)
        }
    }
}

/// Дёргание: один раз, 300 мс, 8 pt. Ключевые точки — прототип.
private struct Shake: GeometryEffect {
    var progress: CGFloat
    var animatableData: CGFloat { get { progress } set { progress = newValue } }

    func effectValue(size: CGSize) -> ProjectionTransform {
        let keys: [CGFloat] = [0, -8, 7, -5, 3, 0]
        let p = (progress - progress.rounded(.down)) * 5
        let i = min(Int(p), 4)
        let x = keys[i] + (keys[i + 1] - keys[i]) * (p - CGFloat(i))
        return ProjectionTransform(CGAffineTransform(translationX: x, y: 0))
    }
}

// MARK: - 4. Пейвол, и пропала сеть

/// Навесить на пейвол: PaywallScreen().modifier(PaywallNetwork(model: model))
///
/// Приложение само:
/// - открывает и закрывает пейвол по ui.paywallOpen;
/// - при payStep == .opening поворачивает экран в вертикаль, открывает пейвол и зовёт paywallReady;
/// - по кнопке пейвола зовёт payTap: вернулось true — открывает оплату авторизованному, вход неавторизованному;
/// - зовёт app(active:), когда уходит в фон и возвращается, и home(visible:), когда открывает другой экран и возвращается на Главную.
struct PaywallNetwork: ViewModifier {
    @ObservedObject var model: NetUIModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        let sheet = model.ui.payStep == .sheet
        content
            .blur(radius: sheet ? 7 : 0)                             // Background blur 14 в Figma
            .accessibilityHidden(sheet)
            .overlay {
                GeometryReader { geo in
                    ZStack(alignment: .bottom) {
                        // Тап по затемнению ничего не закрывает и не проходит на пейвол.
                        Color.black.opacity(sheet ? 0.65 : 0)
                            .contentShape(Rectangle())
                            .onTapGesture {}
                            .allowsHitTesting(sheet)
                            .accessibilityHidden(true)
                        if sheet {
                            PaywallOfflineSheet { model.send { $0.sheetClosed(at: $1) } }
                                .transition(reduceMotion ? .opacity : .move(edge: .bottom))
                        }
                        if let toast = model.ui.payToast {
                            NetworkToast(toast: toast, subtitleIndex: 0, shakes: 0)
                                .frame(width: min(geo.size.width - 32, 360))
                                .padding(.bottom, 32)
                                .allowsHitTesting(false)             // лежит на кнопке пейвола, нажатие проходит на неё
                                .transition(.toastSlide(reduceMotion: reduceMotion, delay: 0))
                        }
                    }
                }
                .ignoresSafeArea()
            }
            .animation(.easeOut(duration: 0.38), value: sheet)       // прототип
            .animation(.default, value: model.ui.payToast)
    }
}

/// New UNIVERSAL login sheet, state=1st step. 272 в высоту вместе с нижней safe area.
struct PaywallOfflineSheet: View {
    let onClose: () -> Void
    @State private var drag: CGFloat = 0
    @AccessibilityFocusState private var titleFocused: Bool

    private let white = Color(red: 0xF4 / 255, green: 0xF0 / 255, blue: 0xEF / 255)

    var body: some View {
        VStack(spacing: 0) {
            Text("Продолжим,\nкогда будет интернет")
                .font(.custom("CeraPro-Bold", fixedSize: 24))
                .foregroundColor(white)
                .fixedSize(horizontal: false, vertical: true)       // иначе вторая строка не влезает в 60
                .frame(height: 60)
                .accessibilityAddTraits(.isHeader)
                .accessibilityFocused($titleFocused)
            Text("Как только интернет вернётся,\nпокажем следующий экран")
                .font(.custom("CeraPro-Regular", fixedSize: 16))
                .tracking(-0.32)
                .lineSpacing(3)                                      // строка 19 по макету
                .foregroundColor(Color(white: 0xD3 / 255))
                .fixedSize(horizontal: false, vertical: true)
                .frame(height: 38)
                .padding(.top, 18)
            Button(action: onClose) {
                Text("Хорошо")
                    .font(.custom("CeraPro-Bold", fixedSize: 16))
                    .foregroundColor(Color(red: 16 / 255, green: 19 / 255, blue: 19 / 255))
                    .frame(maxWidth: .infinity)
                    .frame(height: 48)
                    .background(Capsule().fill(Color(red: 0, green: 0xC7 / 255, blue: 0xB2 / 255)))
            }
            .buttonStyle(.plain)
            .padding(.top, 34)
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, 16)
        .padding(.top, 36)
        .frame(maxWidth: .infinity)
        .frame(height: 272, alignment: .top)
        .background(alignment: .top) {
            ZStack(alignment: .top) {
                Color(red: 16 / 255, green: 19 / 255, blue: 19 / 255)
                Image("sheet_back").resizable()                      // слой Back из компонента, имя ассета условное
                    .accessibilityHidden(true)
                Capsule().fill(.white.opacity(0.4)).frame(width: 48, height: 4).padding(.top, 8)
            }
        }
        .clipShape(TopRounded(radius: 36))
        .offset(y: drag)
        .gesture(
            DragGesture()
                .onChanged { drag = max(0, $0.translation.height) }
                .onEnded {                                           // порог — прототип: 100 pt или быстрый рывок
                    if $0.translation.height > 100 || $0.predictedEndTranslation.height > 200 { onClose() }
                    else { withAnimation(.easeOut(duration: 0.2)) { drag = 0 } }
                }
        )
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape, onClose)                       // жест «назад» VoiceOver — как «Хорошо»
        .onAppear { titleFocused = true }
    }
}

private struct TopRounded: Shape {                                   // в iOS 16 нет UnevenRoundedRectangle
    let radius: CGFloat
    func path(in rect: CGRect) -> Path {
        Path(UIBezierPath(roundedRect: rect, byRoundingCorners: [.topLeft, .topRight],
                          cornerRadii: CGSize(width: radius, height: radius)).cgPath)
    }
}
