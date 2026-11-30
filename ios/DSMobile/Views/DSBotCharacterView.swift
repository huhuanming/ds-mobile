import SwiftUI

struct DSCharacterPaint: Decodable {
    let d: String
    let fill: String
    let opacity: Double
}

struct DSCharacterDef: Decodable {
    let label: String
    let body: String
    let paints: [DSCharacterPaint]
    let eyes: [[Double]] // [cx, cy, w, h, tilt]
}

/// Loads all 23 official ds-bot characters + deterministic lookOf(bot) matching ds-bot/src/client/characters.js.
final class DSCharacterPack {
    static let shared = DSCharacterPack()

    static let defaultShapes = [
        "star", "moon", "cloud", "octopus", "spark", "bear", "puppy", "sprout",
        "bloom", "squircle", "gumdrop", "peanut", "bunny", "kitty", "acorn",
    ]
    static let defaultColors = [
        "red", "orange", "yellow", "green", "cyan", "blue", "violet", "magenta",
    ]
    static let shapeAliases: [String: String] = [
        "zed": "bear", "wave": "octopus", "hex": "bloom", "cushion": "squircle",
        "dolphin": "whale", "turtle": "acorn", "crab": "octopus", "puffer": "cloud",
        "jelly": "octopus", "starfish": "star", "seahorse": "whale",
    ]

    let definitions: [String: DSCharacterDef]
    private var pathCache: [String: Path] = [:]

    private init() {
        if let url = Bundle.main.url(forResource: "DSBotCharacters", withExtension: "json"),
           let data = try? Data(contentsOf: url),
           let decoded = try? JSONDecoder().decode([String: DSCharacterDef].self, from: data) {
            self.definitions = decoded
        } else {
            self.definitions = [:]
        }
    }

    func resolveShape(explicit: String?, botId: String, isMain: Bool) -> String {
        if let raw = explicit?.lowercased(), !raw.isEmpty {
            let mapped = Self.shapeAliases[raw] ?? raw
            if definitions[mapped] != nil { return mapped }
        }
        if isMain { return "whale" }
        return Self.defaultShape(for: botId)
    }

    func resolveColor(explicit: String?, botId: String, isMain: Bool) -> String {
        if let raw = explicit, !raw.isEmpty {
            return raw
        }
        if isMain { return "deepseek" }
        return Self.defaultColor(for: botId)
    }

    /// Exact port of ds-bot fnv1a(text)
    static func fnv1a(_ text: String) -> UInt32 {
        var value: UInt32 = 2166136261
        for unit in text.utf16 {
            value = (value ^ UInt32(unit)) &* 16777619
        }
        return value
    }

    /// Exact port of ds-bot defaultColor(id)
    static func defaultColor(for id: String) -> String {
        let t2 = Int32(bitPattern: fnv1a(id) &+ 1831565813)
        let t2u = UInt32(bitPattern: t2)
        var n = Int32(bitPattern: (t2u ^ (t2u >> 15)) &* (1 | t2u))
        let nu = UInt32(bitPattern: n)
        let part = (nu ^ (nu >> 7)) &* (61 | nu)
        n = Int32(bitPattern: (nu &+ part) ^ nu)
        let finalU = UInt32(bitPattern: n) ^ (UInt32(bitPattern: n) >> 14)
        let idx = Int(Double(finalU) / 4294967296.0 * Double(defaultColors.count))
        return defaultColors[min(max(idx, 0), defaultColors.count - 1)]
    }

    /// Exact port of ds-bot defaultShape(id)
    static func defaultShape(for id: String) -> String {
        var v = fnv1a(id)
        v = (v ^ (v >> 16)) &* 73244475
        v = (v ^ (v >> 13)) &* 3266489909
        v = v ^ (v >> 16)
        return defaultShapes[Int(v) % defaultShapes.count]
    }

    func parsedPath(for svgD: String) -> Path {
        if let cached = pathCache[svgD] { return cached }
        let p = SVGPathParser.parse(svgD)
        pathCache[svgD] = p
        return p
    }
}

/// Fast SVG path parser for M, m, L, l, Z, z (all 23 ds-bot character shapes use M/l/z).
enum SVGPathParser {
    static func parse(_ d: String) -> Path {
        var path = Path()
        let chars = Array(d.utf8)
        let n = chars.count
        var i = 0
        var cx: Double = 0
        var cy: Double = 0
        var startX: Double = 0
        var startY: Double = 0
        var cmd: UInt8 = 0

        func skipSep() {
            while i < n {
                let c = chars[i]
                if c == 32 || c == 44 || c == 9 || c == 10 || c == 13 { i += 1 }
                else { break }
            }
        }

        func readNumber() -> Double? {
            skipSep()
            guard i < n else { return nil }
            let start = i
            if chars[i] == 45 || chars[i] == 43 { i += 1 } // - or +
            var hasDigit = false
            while i < n && chars[i] >= 48 && chars[i] <= 57 { i += 1; hasDigit = true }
            if i < n && chars[i] == 46 { // .
                i += 1
                while i < n && chars[i] >= 48 && chars[i] <= 57 { i += 1; hasDigit = true }
            }
            guard hasDigit else { i = start; return nil }
            let slice = chars[start..<i]
            return Double(String(decoding: slice, as: UTF8.self))
        }

        while i < n {
            skipSep()
            guard i < n else { break }
            let c = chars[i]
            if (c >= 65 && c <= 90) || (c >= 97 && c <= 122) {
                cmd = c
                i += 1
                if cmd == 90 || cmd == 122 { // Z / z
                    path.closeSubpath()
                    cx = startX
                    cy = startY
                    cmd = 0
                }
                continue
            }
            guard let x = readNumber(), let y = readNumber() else {
                i += 1
                continue
            }
            switch cmd {
            case 77: // M
                cx = x; cy = y; startX = x; startY = y
                path.move(to: CGPoint(x: cx, y: cy))
                cmd = 76 // subsequent pairs are L
            case 109: // m
                cx += x; cy += y; startX = cx; startY = cy
                path.move(to: CGPoint(x: cx, y: cy))
                cmd = 108 // subsequent pairs are l
            case 76: // L
                cx = x; cy = y
                path.addLine(to: CGPoint(x: cx, y: cy))
            case 108: // l
                cx += x; cy += y
                path.addLine(to: CGPoint(x: cx, y: cy))
            default:
                break
            }
        }
        return path
    }
}

/// Animated official ds-bot vector character (breathing float, periodic eye blink, bouncy working state).
struct DSBotCharacterView: View {
    let shapeId: String
    let colorName: String
    let seed: String
    var size: CGFloat = 40
    var isWorking: Bool = false
    var animate: Bool = true

    @Environment(\.colorScheme) private var colorScheme

    private var phaseOffset: Double {
        Double(DSCharacterPack.fnv1a(seed) % 1000) / 1000.0 * 6.0
    }

    var body: some View {
        if animate {
            TimelineView(.animation(minimumInterval: 1.0 / 30.0)) { context in
                let t = context.date.timeIntervalSinceReferenceDate + phaseOffset
                characterCanvas(time: t)
            }
            .frame(width: size, height: size)
        } else {
            characterCanvas(time: 0)
                .frame(width: size, height: size)
        }
    }

    private func characterCanvas(time t: Double) -> some View {
        let def = DSCharacterPack.shared.definitions[shapeId]
            ?? DSCharacterPack.shared.definitions["gumdrop"]

        // Breathing float & working bounce
        let speed = isWorking ? 5.2 : 1.9
        let bobY = animate ? sin(t * speed) * (isWorking ? 2.4 : 1.1) : 0
        let tiltDeg = animate ? cos(t * (speed * 0.7)) * (isWorking ? 4.5 : 1.6) : 0
        let scaleY = animate ? 1.0 + sin(t * speed * 2.0) * (isWorking ? 0.035 : 0.012) : 1.0

        // Natural eye blink + occasional double-blink
        let blinkPeriod = 4.2
        let cycle = t.truncatingRemainder(dividingBy: blinkPeriod)
        let isPrimaryBlink = cycle > blinkPeriod - 0.15
        let isDoubleBlink = (Int(t / blinkPeriod) % 3 == 0) && (cycle > blinkPeriod - 0.42 && cycle < blinkPeriod - 0.28)
        let eyeScaleY: CGFloat = (animate && (isPrimaryBlink || isDoubleBlink)) ? 0.12 : 1.0

        // Lively eye gaze / look-around (smoothly glances left, right, up, down, center)
        let gazeTargets: [(Double, Double)] = [
            (0.0, 0.0),
            (3.4, -0.6),
            (-3.2, 0.4),
            (2.2, -2.0),
            (0.0, 0.0),
            (-2.6, -1.4),
            (3.0, 1.2),
        ]
        let gazeSlotDuration = isWorking ? 1.35 : 2.6
        let rawSlot = t / gazeSlotDuration
        let slotIdx = Int(floor(rawSlot))
        let slotFrac = rawSlot - floor(rawSlot)
        let prevIdx = ((slotIdx % gazeTargets.count) + gazeTargets.count) % gazeTargets.count
        let nextIdx = ((slotIdx + 1) % gazeTargets.count + gazeTargets.count) % gazeTargets.count
        // Hold gaze for 78% of slot, then smoothly glide over last 22% with cubic ease-in-out
        let movePhase = max(0.0, min(1.0, (slotFrac - 0.78) / 0.22))
        let eased = movePhase < 0.5
            ? 4.0 * movePhase * movePhase * movePhase
            : 1.0 - pow(-2.0 * movePhase + 2.0, 3.0) / 2.0
        let eyeDX = animate ? (gazeTargets[prevIdx].0 + (gazeTargets[nextIdx].0 - gazeTargets[prevIdx].0) * eased) : 0.0
        let eyeDY = animate ? (gazeTargets[prevIdx].1 + (gazeTargets[nextIdx].1 - gazeTargets[prevIdx].1) * eased) : 0.0

        return Canvas { ctx, canvasSize in
            guard let def else { return }
            let scale = min(canvasSize.width, canvasSize.height) / 100.0
            ctx.translateBy(x: canvasSize.width / 2, y: canvasSize.height / 2 + bobY * scale)
            ctx.rotate(by: .degrees(tiltDeg))
            ctx.scaleBy(x: scale, y: scale * scaleY)
            ctx.translateBy(x: -50, y: -50)

            let bodyPath = DSCharacterPack.shared.parsedPath(for: def.body)
            let eoStyle = FillStyle(eoFill: true)

            if colorName.lowercased() == "aurora" {
                let grad = Gradient(colors: [Color(hex: 0xA4FFB0), Color(hex: 0x00F0E4), Color(hex: 0x2E9EF7)])
                ctx.fill(bodyPath, with: .linearGradient(grad, startPoint: CGPoint(x: 18, y: 10), endPoint: CGPoint(x: 78, y: 92)), style: eoStyle)
            } else {
                ctx.fill(bodyPath, with: .color(Color(dsColorName: colorName, dark: colorScheme == .dark)), style: eoStyle)
            }

            // Extra paint layers (e.g. whale's white belly)
            for layer in def.paints {
                let lp = DSCharacterPack.shared.parsedPath(for: layer.d)
                let fillColor: Color = (layer.fill.lowercased() == "#fff" || layer.fill.lowercased() == "#ffffff")
                    ? .white
                    : Color(dsColorName: layer.fill)
                ctx.fill(lp, with: .color(fillColor.opacity(layer.opacity)))
            }

            // Animated eyes (dark capsule cutouts with smooth gaze + blink)
            let eyeColor: Color = colorScheme == .dark ? Color(hex: 0x181A1F) : Color(hex: 0x1E2026)
            for eye in def.eyes where eye.count >= 5 {
                let cx = eye[0] + eyeDX, cy = eye[1] + eyeDY, w = eye[2], h = eye[3], tilt = eye[4]
                ctx.drawLayer { eyeCtx in
                    eyeCtx.translateBy(x: cx, y: cy)
                    eyeCtx.rotate(by: .degrees(tilt))
                    eyeCtx.scaleBy(x: 1.0, y: eyeScaleY)
                    let rect = CGRect(x: -w / 2, y: -h / 2, width: w, height: h)
                    let capsule = Path(roundedRect: rect, cornerRadius: w / 2)
                    eyeCtx.fill(capsule, with: .color(eyeColor))
                }
            }
        }
    }
}

/// Unified Bot Avatar: shows custom photo if uploaded, otherwise animated ds-bot official character.
struct BotAvatarView: View {
    @EnvironmentObject private var store: AppStore
    let bot: BotItem
    var size: CGFloat = 40
    var showMainStar: Bool = false
    var showWorkingDot: Bool = false
    var animate: Bool = true

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            if let ref = bot.avatarRef, let uiImage = store.avatars[ref] {
                Image(uiImage: uiImage)
                    .resizable()
                    .scaledToFill()
                    .frame(width: size, height: size)
                    .clipShape(Circle())
            } else {
                DSBotCharacterView(
                    shapeId: bot.resolvedShape,
                    colorName: bot.resolvedColor,
                    seed: bot.id,
                    size: size,
                    isWorking: bot.isWorking,
                    animate: animate
                )
            }

            if showMainStar && bot.isMain {
                Image(systemName: "star.fill")
                    .font(.system(size: max(12, size * 0.28), weight: .bold))
                    .foregroundStyle(Color(hex: 0xFFB020))
                    .shadow(color: .black.opacity(0.25), radius: 2, y: 1)
                    .offset(x: 3, y: 3)
            } else if showWorkingDot && bot.isWorking {
                Circle()
                    .fill(Color(hex: 0x10B981))
                    .frame(width: max(9, size * 0.24), height: max(9, size * 0.24))
                    .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 2))
                    .offset(x: 1, y: 1)
            }
        }
        .frame(width: size, height: size)
    }
}

/// 2x2 Group Chat mini-avatar grid matching ds-bot sidebar (e.g. 需求交付).
struct RoomAvatarGridView: View {
    @EnvironmentObject private var store: AppStore
    let memberIds: [String]
    var size: CGFloat = 40

    private var members: [BotItem] {
        let matched = memberIds.compactMap { id in store.bots.first { $0.id == id } }
        return Array(matched.prefix(4))
    }

    var body: some View {
        if members.isEmpty {
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .fill(Color(dsColorName: "violet").opacity(0.15))
                .frame(width: size, height: size)
                .overlay {
                    Image(systemName: "person.3.fill")
                        .font(.subheadline)
                        .foregroundStyle(Color(dsColorName: "violet"))
                }
        } else {
            let cell = size * 0.46
            VStack(spacing: 2) {
                HStack(spacing: 2) {
                    miniCell(index: 0, cell: cell)
                    miniCell(index: 1, cell: cell)
                }
                HStack(spacing: 2) {
                    miniCell(index: 2, cell: cell)
                    miniCell(index: 3, cell: cell)
                }
            }
            .frame(width: size, height: size)
        }
    }

    @ViewBuilder
    private func miniCell(index: Int, cell: CGFloat) -> some View {
        if index < members.count {
            BotAvatarView(bot: members[index], size: cell, animate: false)
        } else {
            Color.clear.frame(width: cell, height: cell)
        }
    }
}
