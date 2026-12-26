import Foundation

/// An announcement of the authority, already checked against its signature.
public struct Duyuru: Equatable, Hashable { public let zaman: Date, metin: String }

/// Everything a screen needs, as one value: draw it, and draw it again whenever `KairoMesh.durum` changes.
public struct Durum: Equatable {
    public internal(set) var calisiyor = false
    /// Name of the authority the calls go to, or nil when the host app has no valid authority code.
    public internal(set) var kurum: String?
    /// The caller's latest call and how far it has come, or nil.
    public internal(set) var cagri: SonCagri?
    /// A call is being prepared: the text is understood, the call sealed.
    public internal(set) var hazirlaniyor = false
    /// A withdrawn call (or one "Güvendeyim" replaced) can be put back with `geriAl`.
    public internal(set) var geriAlinabilir = false
    public internal(set) var internet = false
    /// Bluetooth is on and this app may use it.
    public internal(set) var bluetoothAcik = true
    /// May a call carry the location? nil: not asked yet.
    public internal(set) var konumIzni: Bool?
    /// Phones in reach that can carry the call.
    public internal(set) var yakin = 0
    public internal(set) var sesCaliyor = false
    public internal(set) var duyurular: [Duyuru] = []
}

/// Something that happened once. Its text is Turkish and fit to be shown.
public enum Olay {
    case cagriGonderildi, kurumAldi, kurumYaniti
    /// A second tap within seconds: the call is on its way already.
    case cagriZatenYolda
    /// The call went without a location because the permission is missing.
    case konumIzniYok
    case hata
}
