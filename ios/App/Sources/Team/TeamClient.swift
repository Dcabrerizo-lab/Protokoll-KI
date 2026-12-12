import CryptoKit
import Foundation
import ProtokollCore

/// HTTPS zum Hausserver mit festgelegtem Zertifikat: Es zählt nur der SHA-256-Fingerabdruck aus der Einladung
/// (wie pc/pkpc/hausclient.py). Keine fremde Zertifizierungsstelle, kein Dienst außerhalb der Einrichtung.
final class PinnedSession: NSObject, URLSessionDelegate, @unchecked Sendable {
    let fingerprint: String
    private(set) lazy var session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 120
        c.waitsForConnectivity = false
        c.httpAdditionalHeaders = ["User-Agent": "ProtokollKI-iOS"]
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()

    init(fingerprint: String) { self.fingerprint = fingerprint.lowercased() }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first else {
            completionHandler(.performDefaultHandling, nil)
            return
        }
        let der = SecCertificateCopyData(leaf) as Data
        let hex = SHA256.hash(data: der).map { String(format: "%02x", $0) }.joined()
        if !fingerprint.isEmpty && hex == fingerprint {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }

    /// Anfrage an die erste erreichbare Adresse; Rückgabe (HTTP-Code, JSON)
    func request(_ urls: [String], _ method: String, _ path: String, token: String = "", body: JValue? = nil) async throws -> (Int, JValue) {
        var lastError: Error = URLError(.cannotConnectToHost)
        for base in urls {
            guard let url = URL(string: base.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + path) else { continue }
            var r = URLRequest(url: url)
            r.httpMethod = method
            if !token.isEmpty { r.setValue(token, forHTTPHeaderField: "X-Team-Token") }
            if let body {
                r.setValue("application/json", forHTTPHeaderField: "Content-Type")
                r.httpBody = Data(body.jsonText.utf8)
            }
            do {
                let (data, resp) = try await session.data(for: r)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                let json = JValue.parse(String(decoding: data, as: UTF8.self)) ?? .object([:])
                return (code, json)
            } catch {
                lastError = error
            }
        }
        throw lastError
    }
}

/// Verbindung eines Teams zum Hausserver (TeamTransport für TeamSession aus ProtokollCore)
struct TeamClient: TeamTransport {
    static let api = "/api/v1/team"
    let membership: TeamMembership
    let pinned: PinnedSession

    init(_ m: TeamMembership) {
        membership = m
        pinned = PinnedSession(fingerprint: m.fingerprint)
    }

    func sync(since: Int) async throws -> (Int, JValue) {
        try await pinned.request(membership.urls, "GET", "\(Self.api)/\(membership.teamId)/sync?since=\(since)", token: membership.token)
    }

    func put(rid: String, blob: String, base: Int) async throws -> (Int, JValue) {
        try await pinned.request(membership.urls, "PUT", "\(Self.api)/\(membership.teamId)/records/\(rid)", token: membership.token,
                                 body: .object(["blob": .string(blob), "base": .num(base)]))
    }

    func invite(role: String, hours: Double) async throws -> (Int, JValue) {
        try await pinned.request(membership.urls, "POST", "\(Self.api)/\(membership.teamId)/invite", token: membership.token,
                                 body: .object(["role": .string(role), "hours": .num(Int(hours))]))
    }

    /// Selbst austreten (Zugang wird auf dem Hausserver gesperrt)
    func leave() async throws -> (Int, JValue) {
        try await pinned.request(membership.urls, "POST", "\(Self.api)/\(membership.teamId)/members/\(membership.memberId)/remove",
                                 token: membership.token, body: .object([:]))
    }

    /// Einladung einlösen: neues Mitglied mit eigenem Zugang
    static func join(_ inv: TeamInvite, name: String) async throws -> TeamMembership {
        let p = PinnedSession(fingerprint: inv.fingerprint)
        let (code, res) = try await p.request(inv.urls, "POST", "\(api)/\(inv.teamId)/join", body: .object(["code": .string(inv.code)]))
        guard code == 200, let mid = res["memberId"]?.stringValue, let tok = res["token"]?.stringValue else {
            throw TeamError(code, res["error"]?.stringValue ?? "Beitritt fehlgeschlagen")
        }
        return TeamMembership(urls: inv.urls, fingerprint: inv.fingerprint, teamId: inv.teamId, key: inv.key, memberId: mid,
                              token: tok, role: res["role"]?.stringValue ?? "edit", name: inv.name)
    }
}
