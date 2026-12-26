#if os(iOS)
import AVFoundation

/// A loud repeating tone so rescuers can find a person they cannot see. Plays through the speaker even when the
/// ringer is silent.
final class Siren {
    private var oynatici: AVAudioPlayer?
    private var sayac: Timer?
    private var suresiz = false
    let onDurum: (Bool) -> Void

    init(onDurum: @escaping (Bool) -> Void) { self.onDurum = onDurum }

    /// `sure` nil: until the caller stops it (the authority never shortens that one). Rung by the authority it is half a
    /// minute on, half a minute off, so the team can listen for an answer in between. False: it could not be played.
    func baslat(sure: TimeInterval? = nil) -> Bool {
        if suresiz { return true }
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, options: .mixWithOthers) // a session that mixes may also start with the screen locked
        try? s.setActive(true)
        if oynatici == nil {
            oynatici = try? AVAudioPlayer(data: Siren.ton())
            oynatici?.numberOfLoops = -1
        }
        guard let o = oynatici, o.play() else { oynatici = nil; return false }
        suresiz = sure == nil
        sayac?.invalidate()
        o.volume = 1
        if let sure {
            let basi = Date()
            sayac = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
                let t = Date().timeIntervalSince(basi)
                if t >= sure { self?.durdur() } else { self?.oynatici?.volume = t.truncatingRemainder(dividingBy: 60) < 30 ? 1 : 0 }
            }
        }
        onDurum(true)
        return true
    }

    func durdur() {
        sayac?.invalidate(); sayac = nil
        oynatici?.stop(); oynatici = nil
        suresiz = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) // gives the host its sound back
        onDurum(false)
    }

    /// 0.7 s of 3.1 kHz (a whistle's pitch, carries well through debris) then 0.9 s silence, as 16-bit mono WAV.
    private static func ton() -> Data {
        let hz = 22050, n = Int(Double(hz) * 1.6)
        var ornek = [Int16](repeating: 0, count: n)
        for i in 0..<Int(Double(hz) * 0.7) { ornek[i] = Int16(sin(2 * Double.pi * 3100 * Double(i) / Double(hz)) * 30000) }
        var d = Data()
        func ekle<T>(_ v: T) { withUnsafeBytes(of: v) { d.append(contentsOf: $0) } }
        d.append(contentsOf: Array("RIFF".utf8)); ekle(UInt32(36 + n * 2).littleEndian); d.append(contentsOf: Array("WAVEfmt ".utf8))
        ekle(UInt32(16).littleEndian); ekle(UInt16(1).littleEndian); ekle(UInt16(1).littleEndian); ekle(UInt32(hz).littleEndian)
        ekle(UInt32(hz * 2).littleEndian); ekle(UInt16(2).littleEndian); ekle(UInt16(16).littleEndian)
        d.append(contentsOf: Array("data".utf8)); ekle(UInt32(n * 2).littleEndian)
        for o in ornek { ekle(o.littleEndian) }
        return d
    }
}
#endif
