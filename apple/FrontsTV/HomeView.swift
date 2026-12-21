import SwiftUI
import FrontsShared

/// One horizontal row of the home screen, backed by the Fronts feed.
@MainActor
final class FeedRow: ObservableObject, Identifiable {
    let id: String
    let title: String
    let type: String?
    let channel: String?
    @Published var items: [FeedItem] = []
    private var cursor: String?
    private var done = false
    private var loading = false

    init(_ title: String, type: String?, channel: String? = nil) {
        self.id = title; self.title = title; self.type = type; self.channel = channel
    }

    func load(_ core: AppleCore) async {
        guard !loading, !done else { return }
        loading = true
        defer { loading = false }
        do {
            let page = try await core.feed(type: type, channel: channel, cursor: cursor)
            let seen = Set(items.map { $0.id })
            items.append(contentsOf: page.items.filter { !seen.contains($0.id) })
            cursor = page.nextCursor
            done = page.nextCursor == nil || page.items.isEmpty
        } catch {
            done = true
        }
    }
}

struct HomeView: View {
    @EnvironmentObject var model: AppModel
    @State private var featured: Site.Featured?
    @State private var resume: [FeedItem] = []
    @StateObject private var rows = RowsHolder()

    var body: some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 48) {
                HStack {
                    Text("FRONTS.CO").font(.system(size: 34, weight: .bold, design: .serif)).kerning(6)
                    Text("TV").font(.caption.bold()).foregroundStyle(Theme.amber)
                    Spacer()
                    Button(model.signedIn ? "Account" : "Sign in") { model.showSignIn = true }
                }
                if let f = featured { HeroView(featured: f) }
                if !resume.isEmpty {
                    RowView(title: "Continue watching", items: resume, onLast: {})
                }
                ForEach(rows.rows) { row in
                    RowContainer(row: row)
                }
            }
            .padding(.horizontal, 80)
            .padding(.vertical, 40)
        }
        .task {
            featured = try? await model.core.site.featured()
            for r in rows.rows { await r.load(model.core) }
        }
        .onAppear {
            model.refreshAccount()
            resume = model.core.history.inProgress().prefix(20).map { $0.item }
        }
    }
}

@MainActor
final class RowsHolder: ObservableObject {
    let rows = [
        FeedRow("Latest", type: "video"),
        FeedRow("WarFronts", type: "video", channel: "warfronts"),
        FeedRow("Insider", type: "video", channel: "analysis"),
        FeedRow("HomeFronts", type: "video", channel: "homefronts"),
        FeedRow("DefenseFronts", type: "video", channel: "defensefronts"),
        FeedRow("Read & listen", type: "article"),
        FeedRow("Podcasts", type: "podcast"),
    ]
}

private struct RowContainer: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var row: FeedRow
    var body: some View {
        RowView(title: row.title, items: row.items) { Task { await row.load(model.core) } }
    }
}

struct RowView: View {
    let title: String
    let items: [FeedItem]
    let onLast: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(title).font(.headline)
            ScrollView(.horizontal) {
                LazyHStack(spacing: 40) {
                    ForEach(items, id: \.id) { item in
                        NavigationLink(value: item) { CardView(item: item) }
                            .cardStyle()
                            .onAppear { if item.id == items.last?.id { onLast() } }
                    }
                }
                .padding(.vertical, 24)
            }
        }
    }
}

struct CardView: View {
    let item: FeedItem

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .bottomTrailing) {
                AsyncImage(url: URL(string: item.imageUrl ?? "")) { img in
                    img.resizable().aspectRatio(contentMode: .fill)
                } placeholder: { Theme.panel }
                .frame(width: 400, height: 225)
                .clipped()
                if let badge = badge {
                    Text(badge).font(.caption2.bold()).padding(.horizontal, 8).padding(.vertical, 3)
                        .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 4)).padding(10)
                }
            }
            Text(item.title).font(.caption).lineLimit(2).frame(width: 380, height: 60, alignment: .topLeading).padding(10)
        }
    }

    private var badge: String? {
        switch item.type {
        case "article": return "🔊 " + (item.readingMinutes.map { "\($0.intValue) min" } ?? "Listen")
        case "podcast": return "🎧 " + (item.durationSeconds.map { Theme.duration($0.intValue) } ?? "Podcast")
        default: return item.durationSeconds.map { Theme.duration($0.intValue) }
        }
    }
}

struct HeroView: View {
    let featured: Site.Featured

    var body: some View {
        ZStack(alignment: .leading) {
            AsyncImage(url: URL(string: featured.imageUrl ?? "")) { img in
                img.resizable().aspectRatio(contentMode: .fill)
            } placeholder: { Theme.panel }
            .frame(height: 480).frame(maxWidth: .infinity).clipped()
            LinearGradient(stops: [
                .init(color: Theme.panel, location: 0), .init(color: Theme.panel, location: 0.42),
                .init(color: Theme.panel.opacity(0.5), location: 0.6), .init(color: .clear, location: 0.8),
            ], startPoint: .leading, endPoint: .trailing)
            VStack(alignment: .leading, spacing: 18) {
                Text(featured.seriesPath != nil ? "FEATURED SERIES" : "FEATURED").font(.caption).kerning(3).foregroundStyle(Theme.amber)
                Text(featured.title).font(.system(size: 52, weight: .bold, design: .serif)).lineLimit(2)
                if let d = featured.description_ { Text(d).font(.callout).foregroundStyle(.secondary).lineLimit(3) }
                HStack(spacing: 24) {
                    if let w = featured.watch { NavigationLink(value: w) { Label("Watch", systemImage: "play.fill") } }
                    if let p = featured.seriesPath { NavigationLink(value: SeriesRoute(path: p)) { Text("All parts") } }
                }
            }
            .frame(maxWidth: 760, alignment: .leading)
            .padding(48)
        }
        .clipShape(RoundedRectangle(cornerRadius: 24))
    }
}

struct SeriesView: View {
    @EnvironmentObject var model: AppModel
    let path: String
    @State private var series: Site.Series?

    var body: some View {
        VStack(alignment: .leading, spacing: 30) {
            Text(series?.title ?? "Loading…").font(.system(size: 52, weight: .bold, design: .serif))
            if let s = series {
                Text("\(s.parts.count) parts so far · plays straight through").foregroundStyle(.secondary)
                RowView(title: "Parts", items: s.parts, onLast: {})
            }
            Spacer()
        }
        .padding(80)
        .task { series = try? await model.core.site.series(path: path) }
    }
}

enum Theme {
    static let amber = Color(red: 0.85, green: 0.70, blue: 0.42)
    static let panel = Color(red: 0.09, green: 0.11, blue: 0.13)

    static func duration(_ s: Int) -> String {
        let h = s / 3600, m = (s % 3600) / 60, sec = s % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, sec) : String(format: "%d:%02d", m, sec)
    }
}

extension View {
    /// tvOS gets the system focus "card" lift; touch platforms use a plain button.
    @ViewBuilder func cardStyle() -> some View {
        #if os(tvOS)
        self.buttonStyle(.card)
        #else
        self.buttonStyle(.plain)
        #endif
    }
}
