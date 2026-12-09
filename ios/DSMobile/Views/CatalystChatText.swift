#if targetEnvironment(macCatalyst)
import SwiftUI
import UIKit

struct CatalystChatComposer: View {
    let prompt: String
    @Binding var text: String

    var body: some View {
        Editor(prompt: prompt, text: $text)
            .overlay(alignment: .topLeading) {
                if text.isEmpty {
                    Text(prompt)
                        .font(.body)
                        .foregroundStyle(Color(.placeholderText))
                        .lineLimit(1)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
    }

    private struct Editor: UIViewRepresentable {
        let prompt: String
        @Binding var text: String

        func makeUIView(context: Context) -> UITextView {
            let view = makeChatTextView()
            view.font = .preferredFont(forTextStyle: .body)
            view.textColor = .label
            view.adjustsFontForContentSizeCategory = true
            view.delegate = context.coordinator
            return view
        }

        func updateUIView(_ view: UITextView, context: Context) {
            context.coordinator.text = $text
            view.accessibilityLabel = prompt
            // Updating the same string would reset an active selection or marked text.
            if view.text != text {
                view.text = text
            }
        }

        func sizeThatFits(_ proposal: ProposedViewSize, uiView view: UITextView, context: Context) -> CGSize? {
            guard let width = proposal.width, width.isFinite, let font = view.font else { return nil }
            guard width > 0 else { return .zero }
            let height = view.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
            return CGSize(width: width, height: ceil(min(max(height, font.lineHeight), 5 * font.lineHeight)))
        }

        func makeCoordinator() -> Coordinator {
            Coordinator(text: $text)
        }

        final class Coordinator: NSObject, UITextViewDelegate {
            var text: Binding<String>

            init(text: Binding<String>) {
                self.text = text
            }

            func textViewDidChange(_ view: UITextView) {
                text.wrappedValue = view.text
            }
        }
    }
}

struct CatalystSelectableChatText: UIViewRepresentable {
    let text: String
    var markdown = false
    var color: UIColor = .label
    var style: UIFont.TextStyle = .body
    var monospaced = false

    func makeUIView(context: Context) -> UITextView {
        let view = makeChatTextView()
        view.isEditable = false
        view.isScrollEnabled = false
        view.linkTextAttributes = [.foregroundColor: UIColor(Color.dsAccent), .underlineStyle: NSUnderlineStyle.single.rawValue]
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let bodyFont = UIFont.preferredFont(forTextStyle: style, compatibleWith: view.traitCollection)
        let font = monospaced ? UIFont.monospacedSystemFont(ofSize: bodyFont.pointSize, weight: .regular) : bodyFont
        let attributed = attributedText(font: font)
        if !view.attributedText.isEqual(to: attributed) {
            view.attributedText = attributed
        }
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView view: UITextView, context: Context) -> CGSize? {
        let idealWidth = ceil(view.attributedText.size().width)
        let width = min(proposal.width ?? idealWidth, idealWidth)
        guard width > 0 else { return .zero }
        let height = view.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: ceil(height))
    }

    private func attributedText(font: UIFont) -> NSAttributedString {
        let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
        guard markdown, let parsed = try? AttributedString(
            markdown: text, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        ) else {
            return NSAttributedString(string: text, attributes: attributes)
        }

        let result = NSMutableAttributedString()
        for run in parsed.runs {
            let intent = run.inlinePresentationIntent ?? []
            var runAttributes = attributes
            var traits = font.fontDescriptor.symbolicTraits
            if intent.contains(.stronglyEmphasized) { traits.insert(.traitBold) }
            if intent.contains(.emphasized) { traits.insert(.traitItalic) }
            let baseFont = intent.contains(.code) ? UIFont.monospacedSystemFont(ofSize: font.pointSize, weight: .regular) : font
            if let descriptor = baseFont.fontDescriptor.withSymbolicTraits(baseFont.fontDescriptor.symbolicTraits.union(traits)) {
                runAttributes[.font] = UIFont(descriptor: descriptor, size: font.pointSize)
            } else {
                runAttributes[.font] = baseFont
            }
            if intent.contains(.strikethrough) {
                runAttributes[.strikethroughStyle] = NSUnderlineStyle.single.rawValue
            }
            if let link = run.link {
                runAttributes[.link] = link
            }
            result.append(NSAttributedString(string: String(parsed[run.range].characters), attributes: runAttributes))
        }
        return result
    }
}

private func makeChatTextView() -> UITextView {
    let view = ChatTextView(frame: .zero, textContainer: nil)
    view.backgroundColor = .clear
    view.textContainerInset = .zero
    view.textContainer.lineFragmentPadding = 0
    view.isSelectable = true
    return view
}

private final class ChatTextView: UITextView, UIGestureRecognizerDelegate {
    private var selectionStart: UITextPosition?

    override init(frame: CGRect, textContainer: NSTextContainer?) {
        super.init(frame: frame, textContainer: textContainer)
        // Give a drag starting on text priority over the enclosing chat scroll view.
        let selectionDrag = UIPanGestureRecognizer(target: self, action: #selector(selectTextWhileDragging(_:)))
        selectionDrag.allowedScrollTypesMask = []
        selectionDrag.delegate = self
        addGestureRecognizer(selectionDrag)
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool {
        guard let scrollView = other.view as? UIScrollView else { return false }
        return other === scrollView.panGestureRecognizer && (scrollView === self || isDescendant(of: scrollView))
    }

    @objc private func selectTextWhileDragging(_ gesture: UIPanGestureRecognizer) {
        let location = gesture.location(in: self)
        switch gesture.state {
        case .began:
            let translation = gesture.translation(in: self)
            selectionStart = closestPosition(to: CGPoint(x: location.x - translation.x, y: location.y - translation.y))
            becomeFirstResponder()
        case .cancelled, .failed:
            selectionStart = nil
        default:
            break
        }

        if let start = selectionStart, let end = closestPosition(to: location) {
            selectedTextRange = compare(start, to: end) == .orderedDescending
                ? textRange(from: end, to: start)
                : textRange(from: start, to: end)
        }
        if gesture.state == .ended { selectionStart = nil }
    }
}
#endif
