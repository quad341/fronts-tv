import SwiftUI
import AVKit
import FrontsShared

/// Plays Fronts videos/podcasts one after another, for as long as you like (see Site.nextFor).
@MainActor
final class PlaybackController: NSObject, ObservableObject {
    let player = AVPlayer()
    @Published var current: FeedItem?
    @Published var upNext: FeedItem?
    @Published var countdown = 0
    @Published var error: String?

    private var core: AppleCore!
    private var seen = Set<String>()
    private var next: FeedItem?
    private var grantExpiresMs: Int64?
    private var timer: Timer?
    private var endObserver: NSObjectProtocol?
    private var countdownTask: Task<Void, Never>?

    func start(_ item: FeedItem, core: AppleCore) {
        self.core = core
        play(item)
    }

    func play(_ item: FeedItem, resumeAtMs: Int64? = nil, startPlaying: Bool = true) {
        current = item
        seen.insert(item.id)
        upNext = nil
        countdownTask?.cancel()
        error = nil
        Task {
            do {
                let pb = try await core.api.playback(kind: item.type, id: item.id)
                guard let s = pb.streamUrl(), let url = URL(string: s) else { throw URLError(.badURL) }
                grantExpiresMs = pb.expires_at.map { $0.int64Value * 1000 }
                let avItem = AVPlayerItem(url: url)
                let meta = AVMutableMetadataItem()
                meta.identifier = .commonIdentifierTitle
                meta.value = item.title as NSString
                avItem.externalMetadata = [meta]
                observeEnd(of: avItem)
                player.replaceCurrentItem(with: avItem)
                let resume = resumeAtMs ?? {
                    let r = core.history.resumeMs(id: item.id)
                    return r > 15_000 ? r - 5_000 : 0
                }()
                if resume > 0 { await player.seek(to: CMTime(value: resume, timescale: 1000)) }
                if startPlaying { player.play() }
                startTimer()
                next = try? await core.site.nextFor(item: item, history: core.history, sessionSeen: seen)
            } catch {
                self.error = "Couldn't start playback: \(error.localizedDescription)"
            }
        }
    }

    private func observeEnd(of avItem: AVPlayerItem) {
        if let o = endObserver { NotificationCenter.default.removeObserver(o) }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: avItem, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.ended() }
        }
    }

    private func ended() {
        guard let item = current else { return }
        core.history.finished(item: item)
        guard let n = next else { return }
        upNext = n
        countdownTask = Task {
            for s in stride(from: 10, through: 1, by: -1) {
                countdown = s
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
            }
            play(n)
        }
    }

    func playNextNow() { if let n = upNext ?? next { play(n) } }

    /// Every 15 s: save progress, and renew the ~4 h stream token 10 minutes before it expires.
    private func startTimer() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
    }

    private func tick() {
        guard let item = current, let d = player.currentItem?.duration, d.isNumeric else { return }
        let pos = Int64(player.currentTime().seconds * 1000), dur = Int64(d.seconds * 1000)
        if player.rate > 0 { core.history.progress(item: item, positionMs: pos, durationMs: dur) }
        if let exp = grantExpiresMs, exp - Int64(Date().timeIntervalSince1970 * 1000) < 600_000 {
            play(item, resumeAtMs: pos, startPlaying: player.rate > 0)
        }
    }

    func stop() {
        if let item = current, let d = player.currentItem?.duration, d.isNumeric {
            core.history.progress(item: item, positionMs: Int64(player.currentTime().seconds * 1000), durationMs: Int64(d.seconds * 1000))
        }
        timer?.invalidate()
        countdownTask?.cancel()
        player.pause()
    }
}

struct PlayerScreen: View {
    @EnvironmentObject var model: AppModel
    let start: FeedItem
    @StateObject private var pc = PlaybackController()

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            PlayerVC(player: pc.player).ignoresSafeArea()
            if let n = pc.upNext {
                VStack(alignment: .leading, spacing: 10) {
                    Text("UP NEXT").font(.caption).kerning(2).foregroundStyle(.secondary)
                    Text(n.title).font(.headline).lineLimit(2)
                    Text("Playing in \(pc.countdown) s").font(.caption).foregroundStyle(Theme.amber)
                    Button("Play now") { pc.playNextNow() }
                }
                .padding(30).frame(width: 560, alignment: .leading)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20))
                .padding(60)
            }
            if let e = pc.error {
                Text(e).padding(30).background(.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 16))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .onAppear { pc.start(start, core: model.core) }
        .onDisappear { pc.stop() }
    }
}

/// Apple's own player UI (scrubbing, subtitles, Siri remote gestures).
struct PlayerVC: UIViewControllerRepresentable {
    let player: AVPlayer
    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let vc = AVPlayerViewController()
        vc.player = player
        return vc
    }
    func updateUIViewController(_ vc: AVPlayerViewController, context: Context) {
        if vc.player !== player { vc.player = player }
    }
}
