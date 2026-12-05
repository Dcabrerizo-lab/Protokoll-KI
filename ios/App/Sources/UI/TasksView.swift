import ProtokollCore
import SwiftUI

/// Alle Aufgaben aus allen Protokollen und Sprachnotizen
struct TasksView: View {
    @EnvironmentObject var store: MeetingStore
    @State private var showDone = false
    @State private var query = ""

    struct Row: Identifiable {
        let meeting: Meeting
        let task: TaskItem
        var id: String { meeting.id + "/" + task.id }
    }

    var rows: [Row] {
        let q = query.lowercased()
        return store.meetings.flatMap { m in m.tasks.map { Row(meeting: m, task: $0) } }
            .filter { showDone || !$0.task.done }
            .filter { q.isEmpty || $0.task.text.lowercased().contains(q) || $0.task.owner.lowercased().contains(q) }
            .sorted { a, b in
                let da = dueKey(a.task.due), db = dueKey(b.task.due)
                return da != db ? da < db : a.meeting.createdAt > b.meeting.createdAt
            }
    }

    /// "15.12.2026" → 20261215, "offen" ans Ende
    func dueKey(_ s: String) -> Int {
        let p = s.split(separator: ".").compactMap { Int($0) }
        return p.count == 3 ? p[2] * 10000 + p[1] * 100 + p[0] : 99_999_999
    }

    var body: some View {
        NavigationStack {
            List {
                if rows.isEmpty {
                    Text(showDone ? "Keine Aufgaben." : "Keine offenen Aufgaben.").foregroundStyle(.secondary)
                }
                ForEach(rows) { r in
                    NavigationLink(value: r.meeting.id) {
                        TaskRow(task: r.task, subtitle: r.meeting.title) { store.setTaskDone(r.meeting.id, r.task.id, $0) }
                    }
                }
            }
            .searchable(text: $query, prompt: "Aufgaben oder Personen")
            .navigationTitle("Aufgaben")
            .navigationDestination(for: String.self) { MeetingDetailView(id: $0) }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Toggle(isOn: $showDone) { Text("Erledigte") }.toggleStyle(.button)
                }
            }
        }
    }
}
