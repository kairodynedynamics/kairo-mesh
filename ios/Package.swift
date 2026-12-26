// swift-tools-version:5.9
// KairoCore: the protocol for iOS. On Apple platforms it uses CryptoKit; elsewhere (Linux CI, WSL) swift-crypto,
// which has the same API, so the core is built and tested off a Mac too.
// KairoMeshKit: the whole mesh for a host app: radio, uploads, location, saved call. iOS only; off iOS
// only its plain logic is compiled, for the tests.
import PackageDescription

let package = Package(
    name: "KairoMesh",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "KairoCore", targets: ["KairoCore"]), .library(name: "KairoMeshKit", targets: ["KairoMeshKit"])],
    dependencies: [.package(url: "https://github.com/apple/swift-crypto.git", "3.0.0"..<"4.0.0")],
    targets: [
        .target(name: "KairoCore", dependencies: [
            .product(name: "Crypto", package: "swift-crypto", condition: .when(platforms: [.linux, .windows])),
        ]),
        .target(name: "KairoMeshKit", dependencies: ["KairoCore"]),
        .testTarget(name: "KairoCoreTests", dependencies: ["KairoCore"]),
        .testTarget(name: "KairoMeshKitTests", dependencies: ["KairoMeshKit"]),
    ]
)
