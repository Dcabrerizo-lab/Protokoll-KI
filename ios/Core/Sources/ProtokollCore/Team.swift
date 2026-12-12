import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// Teambereich auf dem Hausserver: Ende-zu-Ende verschlüsselte gemeinsame Aufgaben und Protokolle.
/// Gleiches Format und gleicher Ablauf wie pc/pkpc/team.py, die Android-App und die Web-Ansicht (docs/team.md).
public enum TeamCrypto {
    public static let api = "/api/v1/team"
    static let salt = Data("protokollki-team".utf8)

    public static func b64u(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func unb64u(_ s: String) -> Data? {
        var t = s.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while t.count % 4 != 0 { t += "=" }
        return Data(base64Encoded: t)
    }

    public static func newTeamKey() -> String {
        b64u(Data(SymmetricKey(size: .bits256).withUnsafeBytes { Array($0) }))
    }

    public static func parseTeamKey(_ value: String) -> Data? {
        guard let k = unb64u(value), k.count == 32 else { return nil }
        return k
    }

    /// HKDF-SHA256(ikm = K, salt = "protokollki-team", info = "enc:" + teamId, 32 Byte)
    public static func contentKey(_ teamKey: Data, _ teamId: String) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: teamKey), salt: salt,
                               info: Data(("enc:" + teamId).utf8), outputByteCount: 32)
    }

    public static func seal(_ key: SymmetricKey, _ teamId: String, _ rid: String, _ obj: [String: JValue],
                            nonce: Data? = nil) throws -> String {
        let n = try nonce.map { try AES.GCM.Nonce(data: $0) } ?? AES.GCM.Nonce()
        let box = try AES.GCM.seal(Data(JValue.object(obj).jsonText.utf8), using: key, nonce: n,
                                   authenticating: Data("\(teamId)/\(rid)".utf8))
        guard let combined = box.combined else { throw TeamError(0, "Verschlüsselung fehlgeschlagen") }
        return combined.base64EncodedString()
    }

    public static func open(_ key: SymmetricKey, _ teamId: String, _ rid: String, _ blob: String) throws -> [String: JValue] {
        guard let raw = Data(base64Encoded: blob), raw.count > 28 else { throw TeamError(0, "Eintrag beschädigt") }
        let box = try AES.GCM.SealedBox(combined: raw)
        let plain = try AES.GCM.open(box, using: key, authenticating: Data("\(teamId)/\(rid)".utf8))
        guard let text = String(data: plain, encoding: .utf8), case .object(let o)? = JValue.parse(text) else {
            throw TeamError(0, "Eintrag ist kein Objekt")
        }
        return o
    }

    public static func keyHex(_ k: SymmetricKey) -> String { k.withUnsafeBytes { $0.map { String(format: "%02x", $0) }.joined() } }
}

public struct TeamError: Error, CustomStringConvertible {
    public let code: Int
    public let message: String
    public init(_ code: Int, _ message: String) { self.code = code; self.message = message }
    public var description: String { message }
}

extension TeamError: LocalizedError {
    public var errorDescription: String? { message }
}

// MARK: Einladungen

public struct TeamInvite: Equatable, Codable, Sendable {
    public var urls: [String]
    public var fingerprint: String
    public var teamId: String
    public var code: String
    public var key: String
    public var name: String

    public init(urls: [String], fingerprint: String, teamId: String, code: String, key: String, name: String = "") {
        self.urls = urls; self.fingerprint = fingerprint; self.teamId = teamId; self.code = code; self.key = key; self.name = name
    }

    static let reTid = Re("^[a-f0-9]{16}$")

    /// wie urllib.parse.quote_plus
    static func enc(_ s: String) -> String {
        var out = ""
        for b in Array(s.utf8) {
            let c = Character(Unicode.Scalar(b))
            if (b >= 0x30 && b <= 0x39) || (b >= 0x41 && b <= 0x5A) || (b >= 0x61 && b <= 0x7A) || "_.-~".contains(c) {
                out.append(c)
            } else if b == 0x20 {
                out.append("+")
            } else {
                out += String(format: "%%%02X", b)
            }
        }
        return out
    }

    /// wie urllib.parse.parse_qs (leere Werte fallen weg)
    static func parseQuery(_ q: String) -> [String: [String]] {
        var out: [String: [String]] = [:]
        for part in q.split(separator: "&") {
            let kv = part.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            guard kv.count == 2 else { continue }
            func dec(_ s: Substring) -> String {
                String(s).replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? String(s)
            }
            let v = dec(kv[1])
            if !v.isEmpty { out[dec(kv[0]), default: []].append(v) }
        }
        return out
    }

    /// App-Link: protokollki://team?u=…&f=…&t=…&c=…&k=…&n=…
    public var appLink: String {
        let q = urls.map { ("u", $0) } + [("f", fingerprint), ("t", teamId), ("c", code), ("k", key), ("n", name)]
        return "protokollki://team?" + q.map { "\($0.0)=\(TeamInvite.enc($0.1))" }.joined(separator: "&")
    }

    /// Link für den Browser: alles Geheime hinter "#", wird nie an den Server geschickt
    public func webLink(_ baseUrl: String) -> String {
        let frag = [("t", teamId), ("c", code), ("k", key), ("n", name)].map { "\($0.0)=\(TeamInvite.enc($0.1))" }.joined(separator: "&")
        var base = baseUrl
        while base.hasSuffix("/") { base.removeLast() }
        return "\(base)/team/#\(frag)"
    }

    public static func parse(_ text: String) throws -> TeamInvite {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let q: [String: [String]]
        var urls: [String]
        var fp = ""
        if t.lowercased().hasPrefix("protokollki://team") {
            let rest = t.dropFirst("protokollki://team".count)
            guard rest.isEmpty || rest.hasPrefix("?") || rest.hasPrefix("/?") else { throw TeamError(0, "Kein Einladungslink von Protokoll KI") }
            let query = rest.firstIndex(of: "?").map { String(rest[rest.index(after: $0)...]) } ?? ""
            q = parseQuery(query.split(separator: "#").first.map(String.init) ?? "")
            urls = (q["u"] ?? []).filter { $0.hasPrefix("https://") }
            fp = (q["f"]?.first ?? "").lowercased()
        } else if let comps = URLComponents(string: t), comps.scheme == "https", let host = comps.host,
                  comps.path.hasSuffix("/team") || comps.path.hasSuffix("/team/") {
            q = parseQuery(comps.percentEncodedFragment ?? "")
            urls = ["https://" + host + (comps.port.map { ":\($0)" } ?? "")]
        } else {
            throw TeamError(0, "Kein Einladungslink von Protokoll KI")
        }
        func g(_ k: String) -> String { q[k]?.first ?? "" }
        guard reTid.matches(g("t")), !g("c").isEmpty, TeamCrypto.parseTeamKey(g("k")) != nil, !urls.isEmpty else {
            throw TeamError(0, "Der Einladungslink ist unvollständig")
        }
        return TeamInvite(urls: urls, fingerprint: fp, teamId: g("t"), code: g("c").uppercased(), key: g("k"), name: g("n"))
    }
}

// MARK: Mitgliedschaft und lokaler Stand

public struct TeamMembership: Codable, Equatable, Sendable {
    public var urls: [String]
    public var fingerprint: String
    public var teamId: String
    public var key: String
    public var memberId: String
    public var token: String
    public var role: String
    public var name: String

    public init(urls: [String], fingerprint: String, teamId: String, key: String, memberId: String, token: String,
                role: String = "edit", name: String = "") {
        self.urls = urls; self.fingerprint = fingerprint; self.teamId = teamId; self.key = key
        self.memberId = memberId; self.token = token; self.role = role; self.name = name
    }
}

public struct TeamPending: Codable, Equatable, Sendable {
    public var id: String
    public var patch: [String: JValue]
    public var ts: Int64
}

public struct TeamMember: Codable, Equatable, Sendable {
    public var id: String
    public var role: String
    public var created: Int64
    public var lastSeen: Int64
    public var revoked: Bool
}

public struct TeamState: Codable, Equatable, Sendable {
    public var seq = 0
    public var records: [String: [String: JValue]] = [:]
    public var seqs: [String: Int] = [:]
    public var pending: [TeamPending] = []
    public var members: [TeamMember] = []
    public var role = "edit"
    /// Stand vom Server (entschlüsselt), Grundlage für Feldzusammenführung
    public var server: [String: [String: JValue]] = [:]
    /// Team-Postfach vom Hausserver erlaubt (nil = ältere Server, gilt als erlaubt)
    public var inbox: Bool?
    public var inboxAllowed: Bool { inbox != false }
    public init() {}
}

public protocol TeamTransport: Sendable {
    func sync(since: Int) async throws -> (Int, JValue)
    func put(rid: String, blob: String, base: Int) async throws -> (Int, JValue)
}

public func teamNowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

public func newTeamRecordId(_ kind: String) -> String {
    let hex = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
    return "\(kind.prefix(1))-\(hex.prefix(20))"
}

public func teamApplyPatch(_ base: [String: JValue]?, _ patch: [String: JValue], by: String, ts: Int64) -> [String: JValue] {
    var out = base ?? [:]
    for (k, v) in patch { out[k] = v }
    out["v"] = .num(1)
    out["updatedAt"] = .num(ts)
    out["updatedBy"] = .string(by)
    if base == nil && out["createdAt"] == nil { out["createdAt"] = .num(ts) }
    return out
}

/// Abgleich eines Geräts mit dem Teambereich (gleicher Ablauf wie TeamSession in team.py)
public final class TeamSession: @unchecked Sendable {
    public var membership: TeamMembership
    public var state: TeamState
    let key: SymmetricKey
    let transport: TeamTransport
    public var clock: () -> Int64 = teamNowMs

    public init(_ m: TeamMembership, state: TeamState = TeamState(), transport: TeamTransport) {
        membership = m
        self.state = state
        key = TeamCrypto.contentKey(TeamCrypto.parseTeamKey(m.key) ?? Data(), m.teamId)
        self.transport = transport
    }

    /// Änderung lokal vormerken (auch ohne Verbindung), beim Abgleich geschickt
    public func change(_ rid: String, _ patch: [String: JValue]) {
        let ts = clock()
        state.pending.append(TeamPending(id: rid, patch: patch, ts: ts))
        state.records[rid] = teamApplyPatch(state.records[rid], patch, by: membership.memberId, ts: ts)
    }

    @discardableResult
    public func addTask(_ text: String, owner: String = "offen", due: String = "offen", extra: [String: JValue] = [:]) -> String {
        let rid = newTeamRecordId("task")
        var p: [String: JValue] = ["kind": .string("task"), "text": .string(text), "owner": .string(owner),
                                   "due": .string(due), "done": .bool(false)]
        for (k, v) in extra { p[k] = v }
        change(rid, p)
        return rid
    }

    public func setDone(_ rid: String, _ done: Bool, byName: String = "") {
        change(rid, ["done": .bool(done), "doneAt": .num(done ? clock() : 0), "doneBy": .string(done ? byName : "")])
    }

    public func tasks(includeDeleted: Bool = false) -> [(String, [String: JValue])] {
        state.records.filter { $0.value["kind"]?.stringValue == "task" && (includeDeleted || !($0.value["deleted"]?.truthy ?? false)) }
            .sorted { ($0.value["createdAt"]?.intValue ?? 0, $0.key) < ($1.value["createdAt"]?.intValue ?? 0, $1.key) }
            .map { ($0.key, $0.value) }
    }

    public func records(kind: String) -> [(String, [String: JValue])] {
        state.records.filter { $0.value["kind"]?.stringValue == kind && !($0.value["deleted"]?.truthy ?? false) }
            .sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
    }

    /// Nachricht ins Team-Postfach (to = Mitglieder-IDs, leer = alle; ref = {kind, id} eines Eintrags)
    @discardableResult
    public func sendMessage(_ text: String, to: [String] = [], ref: (kind: String, id: String)? = nil) -> String {
        let rid = newTeamRecordId("n")
        var p: [String: JValue] = ["kind": .string("msg"), "text": .string(text), "to": .array(to.map { .string($0) }),
                                   "from": .string(membership.memberId), "sentAt": .num(clock())]
        if let ref { p["ref"] = .object(["kind": .string(ref.kind), "id": .string(ref.id)]) }
        change(rid, p)
        return rid
    }

    /// Nachrichten an mich oder an alle, älteste zuerst (wie messages() in team.py)
    public func messages() -> [(String, [String: JValue])] {
        let me = membership.memberId
        return state.records.filter { k, v in
            guard v["kind"]?.stringValue == "msg", !(v["deleted"]?.truthy ?? false) else { return false }
            let to = (v["to"]?.arrayValue ?? []).compactMap { $0.stringValue }
            return to.isEmpty || to.contains(me) || v["from"]?.stringValue == me
        }.sorted { a, b in
            (a.value["sentAt"]?.intValue ?? 0, state.seqs[a.key] ?? Int.max, a.key)
                < (b.value["sentAt"]?.intValue ?? 0, state.seqs[b.key] ?? Int.max, b.key)
        }.map { ($0.key, $0.value) }
    }

    public var teamName: String { state.records["team"]?["name"]?.stringValue ?? membership.name }

    public func memberName(_ id: String) -> String { state.records["m-\(id)"]?["name"]?.stringValue ?? "" }

    /// Holt Neues, schickt Ausstehendes; Rückgabe: Zahl der vom Server übernommenen Einträge.
    /// Läuft auf dem Hauptthread wie alle anderen Änderungen am Stand (vorher lief der Abgleich nebenläufig zu
    /// change()/Speichern der Oberfläche: gleichzeitiger Zugriff auf `state`, P2026-12-33). Netzwerk wartet ohne zu blockieren.
    @discardableResult
    @MainActor public func sync() async throws -> Int {
        let got = try await pull()
        var retries = 0
        var dropped = 0
        while let op = state.pending.first {
            let rid = op.id
            let baseSeq = state.seqs[rid] ?? 0
            let serverRec = state.seqs[rid] != nil ? state.server[rid] : nil
            let new = teamApplyPatch(serverRec, op.patch, by: membership.memberId, ts: op.ts)
            let blob = try TeamCrypto.seal(key, membership.teamId, rid, new)
            let (code, res) = try await transport.put(rid: rid, blob: blob, base: baseSeq)
            if code == 200 {
                state.seqs[rid] = res["seq"]?.intValue ?? baseSeq
                state.server[rid] = new
                state.pending.removeFirst()
                state.records[rid] = view(rid)
                continue
            }
            if code == 409 && retries < 20 {
                retries += 1
                if let cur = res["current"], !cur.isNull { accept(cur) }
                continue
            }
            if code == 403 && rid.hasPrefix("n-") {
                // Postfach zentral abgeschaltet: Nachricht verwerfen, Aufgaben und Protokolle trotzdem abgleichen
                state.pending.removeFirst()
                state.records.removeValue(forKey: rid)
                dropped += 1
                continue
            }
            throw TeamError(code, res["error"]?.stringValue ?? "Abgleich fehlgeschlagen")
        }
        if dropped > 0 {
            throw TeamError(403, "Das Team-Postfach ist auf dem Hausserver abgeschaltet. Die Nachricht wurde nicht gesendet.")
        }
        return got
    }

    func view(_ rid: String) -> [String: JValue] {
        var v = state.server[rid]
        for op in state.pending where op.id == rid { v = teamApplyPatch(v, op.patch, by: membership.memberId, ts: op.ts) }
        return v ?? [:]
    }

    @discardableResult
    func accept(_ rec: JValue) -> Bool {
        guard let rid = rec["id"]?.stringValue, let blob = rec["blob"]?.stringValue,
              let obj = try? TeamCrypto.open(key, membership.teamId, rid, blob) else { return false }
        state.server[rid] = obj
        state.seqs[rid] = rec["seq"]?.intValue ?? 0
        state.records[rid] = view(rid)
        return true
    }

    @MainActor func pull() async throws -> Int {
        let (code, res) = try await transport.sync(since: state.seq)
        guard code == 200 else { throw TeamError(code, res["error"]?.stringValue ?? "Abgleich fehlgeschlagen") }
        var n = 0
        for r in res["records"]?.arrayValue ?? [] where accept(r) { n += 1 }
        state.seq = max(state.seq, res["seq"]?.intValue ?? 0)
        state.members = (res["members"]?.arrayValue ?? []).map {
            TeamMember(id: $0["id"]?.stringValue ?? "", role: $0["role"]?.stringValue ?? "",
                       created: Int64($0["created"]?.intValue ?? 0), lastSeen: Int64($0["lastSeen"]?.intValue ?? 0),
                       revoked: $0["revoked"]?.truthy ?? false)
        }
        if let role = res["role"]?.stringValue { state.role = role; membership.role = role }
        if let ib = res["inbox"], !ib.isNull { state.inbox = ib.truthy }
        return n
    }
}
