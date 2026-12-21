import SwiftUI
import AVFoundation
import FrontsShared

/// Reads an article aloud with the system voice, highlighting the sentence being spoken.
@MainActor
final class ArticleReader: NSObject, ObservableObject, AVSpeechSynthesizerDelegate {
    @Published var doc: Doc?
    @Published var current = -1          // utterance index
    @Published var speaking = false
    @Published var error: String?

    private let synth = AVSpeechSynthesizer()
    private var core: AppleCore!
    private var utterances: [Utterance] = []
    private var queued: [AVSpeechUtterance: Int] = [:]

    override init() {
        super.init()
        synth.delegate = self
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
    }

    func load(_ item: FeedItem, core: AppleCore) async {
        self.core = core
        do {
            guard let d = try await core.article(item: item) else { error = "This article has no text (or needs Fronts Insider)."; return }
            doc = d
            utterances = d.utterances
            play(from: 0)
        } catch {
            self.error = "Couldn't load the article: \(error.localizedDescription)"
        }
    }

    /// Best installed English voice: premium, then enhanced, then default.
    private lazy var voice: AVSpeechSynthesisVoice? = {
        let en = AVSpeechSynthesisVoice.speechVoices().filter { $0.language.hasPrefix("en") }
        return en.first { $0.quality == .premium } ?? en.first { $0.quality == .enhanced }
            ?? AVSpeechSynthesisVoice(language: "en-US")
    }()

    func play(from index: Int) {
        synth.stopSpeaking(at: .immediate)
        queued.removeAll()
        guard let d = doc else { return }
        for i in index..<utterances.count {
            let u = utterances[i]
            let s = AVSpeechUtterance(string: core.speakable(text: u.text))
            s.voice = voice
            let isTitle = d.paras[Int(u.para)].kind == Para.Kind.title
            s.postUtteranceDelay = isTitle ? 0.9 : (u.endsPara ? 0.5 : 0.15)
            queued[s] = i
            synth.speak(s)
        }
        speaking = true
    }

    func toggle() {
        if synth.isPaused { synth.continueSpeaking(); speaking = true }
        else if synth.isSpeaking { synth.pauseSpeaking(at: .word); speaking = false }
        else { play(from: max(current, 0)) }
    }

    func stop() { synth.stopSpeaking(at: .immediate); speaking = false }

    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didStart u: AVSpeechUtterance) {
        Task { @MainActor in if let i = self.queued[u] { self.current = i } }
    }

    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didFinish u: AVSpeechUtterance) {
        Task { @MainActor in
            if let i = self.queued[u], i == self.utterances.count - 1 {
                self.speaking = false
                if let item = self.doc?.source { self.core.history.finished(item: item) }
            }
        }
    }
}

struct ReaderView: View {
    @EnvironmentObject var model: AppModel
    let item: FeedItem
    @StateObject private var reader = ArticleReader()

    var body: some View {
        Group {
            if let d = reader.doc {
                content(d)
            } else if let e = reader.error {
                Text(e).foregroundStyle(.secondary).padding(60)
            } else {
                ProgressView()
            }
        }
        .task { await reader.load(item, core: model.core) }
        .onDisappear { reader.stop() }
    }

    private func content(_ d: Doc) -> some View {
        let cur = reader.current >= 0 && reader.current < d.utterances.count ? d.utterances[reader.current] : nil
        return VStack(alignment: .leading, spacing: 20) {
            HStack(spacing: 24) {
                Button(reader.speaking ? "Pause" : "Play") { reader.toggle() }
                Button("Restart") { reader.play(from: 0) }
                Spacer()
                Text(d.byline.map { "By \($0)" } ?? "Fronts").foregroundStyle(.secondary)
            }
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 24) {
                        ForEach(Array(d.paras.enumerated()), id: \.offset) { i, p in
                            paragraph(p, index: i, active: cur?.para == Int32(i) ? cur : nil)
                                .id(i)
                                .onTapGesture { reader.play(from: Int(d.firstUtteranceOf(para: Int32(i)))) }
                        }
                    }
                    .frame(maxWidth: 1100, alignment: .leading)
                    .padding(.bottom, 400)
                }
                .onChange(of: reader.current) { _, _ in
                    if let p = cur?.para { withAnimation { proxy.scrollTo(Int(p), anchor: UnitPoint(x: 0, y: 0.3)) } }
                }
            }
        }
        .padding(60)
    }

    private func paragraph(_ p: Para, index: Int, active: Utterance?) -> some View {
        let font: Font = p.kind == Para.Kind.title ? .system(size: 48, weight: .bold, design: .serif)
            : p.kind == Para.Kind.heading ? .system(size: 34, weight: .bold, design: .serif)
            : .system(size: 30, design: .serif)
        var text = AttributedString(p.text)
        if let u = active {
            let chars = Array(p.text)
            let start = Int(u.start), end = min(Int(u.end), chars.count)
            if start < end,
               let lo = text.index(text.startIndex, offsetByCharacters: start, limitedBy: text.endIndex),
               let hi = text.index(text.startIndex, offsetByCharacters: end, limitedBy: text.endIndex) {
                text[lo..<hi].backgroundColor = Theme.amber.opacity(0.25)
                text[lo..<hi].foregroundColor = .white
            }
        }
        return Text(text).font(font).lineSpacing(10)
            .foregroundStyle(active == nil ? .secondary : .primary)
    }
}

private extension AttributedString {
    func index(_ i: AttributedString.Index, offsetByCharacters n: Int, limitedBy limit: AttributedString.Index) -> AttributedString.Index? {
        var idx = i
        for _ in 0..<n {
            if idx == limit { return nil }
            idx = characters.index(after: idx)
        }
        return idx
    }
}
