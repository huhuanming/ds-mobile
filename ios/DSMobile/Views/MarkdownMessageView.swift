import SwiftUI

/// Renders ds-bot / dsh Markdown replies with native fenced code blocks (language label + copy button).
struct MarkdownMessageView: View {
    let text: String

    private enum Block: Identifiable {
        case prose(id: Int, content: String)
        case code(id: Int, language: String, code: String)

        var id: Int {
            switch self {
            case .prose(let id, _): return id
            case .code(let id, _, _): return id
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(parseBlocks(text)) { block in
                switch block {
                case .prose(_, let content):
                    #if targetEnvironment(macCatalyst)
                    CatalystSelectableChatText(text: content, markdown: true)
                    #else
                    Text(LocalizedStringKey(content))
                        .font(.body)
                        .foregroundStyle(.primary)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                    #endif

                case .code(_, let language, let code):
                    CodeBlockCard(language: language, code: code)
                }
            }
        }
    }

    private func parseBlocks(_ raw: String) -> [Block] {
        var result: [Block] = []
        let lines = raw.components(separatedBy: "\n")
        var proseLines: [String] = []
        var codeLines: [String] = []
        var inCode = false
        var codeLang = ""
        var nextId = 0

        func flushProse() {
            let joined = proseLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !joined.isEmpty {
                result.append(.prose(id: nextId, content: joined))
                nextId += 1
            }
            proseLines.removeAll()
        }

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") {
                if inCode {
                    result.append(.code(id: nextId, language: codeLang, code: codeLines.joined(separator: "\n")))
                    nextId += 1
                    codeLines.removeAll()
                    codeLang = ""
                    inCode = false
                } else {
                    flushProse()
                    codeLang = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                    inCode = true
                }
            } else if inCode {
                codeLines.append(line)
            } else {
                proseLines.append(line)
            }
        }

        if inCode && !codeLines.isEmpty {
            result.append(.code(id: nextId, language: codeLang, code: codeLines.joined(separator: "\n")))
        } else {
            flushProse()
        }
        return result
    }
}

private struct CodeBlockCard: View {
    let language: String
    let code: String
    @State private var copied = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(language.isEmpty ? "code" : language)
                    .font(.system(.caption2, design: .monospaced).weight(.semibold))
                    .foregroundStyle(Color(white: 0.72))
                Spacer()
                Button {
                    UIPasteboard.general.string = code
                    withAnimation { copied = true }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                        withAnimation { copied = false }
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: copied ? "checkmark" : "doc.on.doc")
                        Text(copied ? "已复制" : "复制")
                    }
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(copied ? .green : Color(white: 0.8))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(Color(white: 0.14))

            ScrollView(.horizontal, showsIndicators: false) {
                Group {
                    #if targetEnvironment(macCatalyst)
                    CatalystSelectableChatText(text: code, color: UIColor(white: 0.94, alpha: 1), style: .footnote, monospaced: true)
                    #else
                    Text(code)
                        .font(.system(.footnote, design: .monospaced))
                        .foregroundStyle(Color(white: 0.94))
                        .textSelection(.enabled)
                    #endif
                }
                .padding(12)
            }
            .background(Color(white: 0.10))
        }
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .stroke(Color.white.opacity(0.08), lineWidth: 0.5)
        )
    }
}
