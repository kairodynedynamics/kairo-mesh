import XCTest

// Runs the real app on a simulator. Simulators have no Bluetooth, so this covers what can be checked without radio:
// the emergency screen, undoing a mistaken tap, the countdown, sealing a call, and that the identity survives a relaunch.
final class KairoMeshUITests: XCTestCase {
    // The Bluetooth and location permission prompts belong to SpringBoard and would swallow the first taps. On a fresh
    // install both appear, one after the other; the location one says "Allow While Using App".
    // kurumYok: start as a build with no authority built in; otherwise a test authority whose address does not exist
    private func launch(_ app: XCUIApplication, kurumYok: Bool = false, enBuyukYazi: Bool = false) {
        // never the live demo authority: CI simulators have internet, and their calls reached its dashboard
        app.launchArguments = kurumYok ? ["-demoKurumYok"] : ["-testKurumu"]
        app.launchArguments.append("-uzunGeriSayim")
        if enBuyukYazi { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] }
        app.launch()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons.matching(NSPredicate(format:
            "label IN {'Allow', 'OK', 'İzin Ver', 'Tamam', 'Allow While Using App', 'Uygulamayı Kullanırken İzin Ver', 'Change to Always Allow'}")).firstMatch
        for _ in 0..<3 where allow.waitForExistence(timeout: 5) { allow.tap() }
        XCTAssertTrue(app.buttons["ana"].waitForExistence(timeout: 10), "emergency screen shown")
    }

    // isHittable is already true when only part of a tall button shows at the bottom edge, and a tap at its centre
    // then lands off screen (iPhone, 0.6.1 layout): scroll until the whole element sits clear of the edges
    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication, direction: String = "up") {
        let sv = app.scrollViews.firstMatch
        let ekran = app.windows.firstMatch.frame
        func gorunur() -> Bool {
            element.exists && element.isHittable && element.frame.minY > ekran.minY + 100 && element.frame.maxY < ekran.maxY - 100
        }
        for _ in 0..<12 where !gorunur() {
            if direction == "up" { sv.swipeUp(velocity: .slow) } else { sv.swipeDown(velocity: .slow) }
        }
    }

    private func log(_ app: XCUIApplication, contains text: String, timeout: TimeInterval = 10) -> Bool {
        let predicate = NSPredicate(format: "label CONTAINS %@", text)
        return app.staticTexts.matching(identifier: "log").matching(predicate).firstMatch.waitForExistence(timeout: timeout)
    }

    private func ana(_ app: XCUIApplication, _ yazi: String, timeout: TimeInterval = 10) {
        let p = NSPredicate(format: "label CONTAINS %@", yazi)
        XCTAssertTrue(app.buttons.matching(identifier: "ana").matching(p).firstMatch.waitForExistence(timeout: timeout), "main button: \(yazi)")
    }

    // A picture of the screen for the CI artifact, and Apple's own check of it: labels and touch areas. (Its check for cut
    // text flags every two-line text; testLargestText takes the pictures that show whether anything is cut.)
    private func ekran(_ app: XCUIApplication, _ ad: String) throws {
        let resim = XCTAttachment(screenshot: app.screenshot())
        resim.name = ad
        resim.lifetime = .keepAlways
        add(resim)
        if #available(iOS 17.0, *) {
            try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion])
        }
    }

    // Without an authority the call is refused and the screen says why; with the built-in one it is sealed and queued.
    // (Codes no root approved are refused in KurumKoduTests: there is no screen to enter one any more.)
    func testEmergencyCall() throws {
        let app = XCUIApplication()
        launch(app, kurumYok: true)
        XCTAssertTrue(app.staticTexts["uyari"].label.contains("kurum tanımlı değil"))
        ana(app, "Önce durumunuzu seçin")
        try ekran(app, "1-kurum-yok")
        app.buttons["tur_enkaz"].tap()
        XCTAssertEqual(app.buttons["tur_enkaz"].value as? String, "seçili")
        app.buttons["tur_enkaz"].tap() // a second tap undoes a mistaken one
        XCTAssertEqual(app.buttons["tur_enkaz"].value as? String, "seçili değil")
        app.buttons["tur_enkaz"].tap()
        ana(app, "Çağrıyı gönder")
        app.buttons["ana"].tap()
        XCTAssertFalse(app.buttons["iptal"].waitForExistence(timeout: 2), "no countdown for a call that cannot go")

        app.terminate()
        launch(app)
        if !app.buttons["tur_enkaz"].waitForExistence(timeout: 3) { return XCTFail("a new launch starts on the form") }
        app.buttons["tur_enkaz"].tap()
        try ekran(app, "2-secili")
        // a stray tap must not send: the countdown can be cancelled, and nothing is sealed
        app.buttons["ana"].tap()
        XCTAssertTrue(app.buttons["iptal"].waitForExistence(timeout: 3))
        app.buttons["iptal"].tap()
        XCTAssertFalse(log(app, contains: "ACIL_GONDERILDI", timeout: 7), "cancelled during the countdown")
        XCTAssertFalse(app.buttons["iptal"].exists)
        app.buttons["ana"].tap()
        app.buttons["hemenGonder"].tap()
        XCTAssertTrue(log(app, contains: "ACIL_GONDERILDI", timeout: 20))
        let izin = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons.matching(NSPredicate(format: "label IN {'Allow', 'İzin Ver'}")).firstMatch
        if izin.waitForExistence(timeout: 5) { izin.tap() } // notifications, asked after the first call
        ana(app, "Sesli sinyal çal")
        XCTAssertTrue(app.staticTexts["acilDurum"].label.hasPrefix("Çağrınız"))
        try ekran(app, "3-yolda")

        // the same call after a restart; then withdrawn, and put back with one tap
        app.terminate()
        launch(app)
        XCTAssertTrue(app.staticTexts["acilDurum"].waitForExistence(timeout: 5))
        scrollTo(app.buttons["duzelt"], in: app)
        app.buttons["duzelt"].tap()
        ana(app, "Geri al")
        try ekran(app, "4-geri-cekildi")
        app.buttons["ana"].tap()
        ana(app, "Sesli sinyal çal")
        XCTAssertTrue(log(app, contains: "GERI_ALINDI"))
    }

    // The largest text size: everything is reachable, and the whole call can be made
    func testLargestText() throws {
        let app = XCUIApplication()
        launch(app, enBuyukYazi: true)
        if app.staticTexts["acilDurum"].exists { // the call of another test is on the screen
            let baska = app.buttons["Başka bir çağrı yap"]
            scrollTo(baska, in: app)
            baska.tap()
        }
        XCTAssertTrue(app.buttons["tur_enkaz"].waitForExistence(timeout: 5))
        try ekran(app, "5-buyuk-ust")
        scrollTo(app.buttons["tur_gida_su"], in: app)
        try ekran(app, "6-buyuk-orta")
        app.buttons["tur_gida_su"].tap()
        app.scrollViews.firstMatch.swipeUp()
        try ekran(app, "7-buyuk-ayrinti")
        app.buttons["ana"].tap()
        XCTAssertTrue(app.buttons["iptal"].waitForExistence(timeout: 3))
        XCTAssertTrue(app.buttons["hemenGonder"].isHittable, "both countdown buttons are on the screen")
        add({ let r = XCTAttachment(screenshot: app.screenshot()); r.name = "8-buyuk-geri-sayim"; r.lifetime = .keepAlways; return r }())
        app.buttons["iptal"].tap()
    }

    func testKeepsIdentityAcrossLaunches() {
        let app = XCUIApplication()
        launch(app)
        let ready = app.staticTexts.matching(identifier: "log").firstMatch
        XCTAssertTrue(log(app, contains: "READY code="))
        let code = ready.label.components(separatedBy: "READY code=")[1].prefix(44)
        app.terminate()
        launch(app)
        XCTAssertTrue(log(app, contains: "READY code=\(code)", timeout: 30), "identity is kept in the Keychain across launches")
    }
}
