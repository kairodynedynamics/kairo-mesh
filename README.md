<div align="center">

# KairoMesh

**When the network is down, the call for help still reaches the authority.**

Phones carry each other's encrypted messages over Bluetooth with no internet. A call for help from under the rubble<br>
is sealed to the disaster authority (AFAD, a provincial disaster unit, a municipality) and delivered by the first phone that gets online.<br>
For natural disasters that take the network down. Not for everyday emergencies: when the network works, call 112.

[![Live demo](https://img.shields.io/badge/live_demo-run_the_simulation-2da77a?style=for-the-badge)](https://kairodynedynamics.com/simulasyon.html)

![status](https://img.shields.io/badge/status-research_prototype-f2b134)
![tests](https://img.shields.io/badge/tests-117_passing-2da77a)
![dependencies](https://img.shields.io/badge/dependencies-0-2da77a)
![node](https://img.shields.io/badge/node-24-8b949e)
![licence](https://img.shields.io/badge/licence-source--available-8b949e)
[![ci](https://github.com/kairodynedynamics/kairo-mesh/actions/workflows/ci.yml/badge.svg)](https://github.com/kairodynedynamics/kairo-mesh/actions/workflows/ci.yml)

<img src="assets/courier.svg" alt="A sealed message is handed to a passer-by, carried between two neighbourhoods and delivered" width="760">

</div>

## The idea

When cell towers fail or get switched off, phones can still talk to phones nearby. If the person you are writing to is not nearby, someone has to carry your message to them. Kairo decides **who** should carry it, makes sure they **cannot read it**, and makes large content **survive a bad radio link**.

It starts from the idea behind Bitchat and works on what Bitchat's own whitepaper lists as open.

| | Problem | Kairo's approach | Code |
|---|---|---|---|
| 🧭 | Messages are lost when the recipient is out of reach | Couriers chosen by how often they meet the recipient | [`sim.js`](src/sim.js) · [`node.js`](src/node.js) |
| 🧩 | Large content does not complete over lossy links | Fountain-coded fragments: any sufficient set of packets rebuilds it | [`fountain.js`](src/fountain.js) |
| 🎭 | A fixed identifier makes a device trackable | On-air identifier rotates every 15 minutes | [`ids.js`](src/ids.js) |
| 🧾 | Anyone can make couriers drop mail | Delivery receipts only the recipient can produce | [`node.js`](src/node.js) |

## Measured, not claimed

<div align="center">
<img src="assets/results.svg" alt="Delivery rate by courier rule in a sparse area" width="760">
</div>

"tx" is transmissions per message. The honest reading:

- **At equal cost, Kairo matches blind spraying with half the stored copies** and 10–20% fewer transmissions. Storage is the scarce resource on a courier's phone.
- Against the default budget in the Bitchat whitepaper, delivery rises from 69% to 85% here and from 90% to 99.5% in a denser area, **but with twice the transmissions**. Most of that gap is working harder, not smarter.
- The price is delay: the median is 5–25% longer.
- A 30 KB item completes with **2 to 4.6 times fewer packets** over a lossy link without feedback.

The baseline is our reimplementation of the published rule, not Bitchat's code, and everything above is simulation. Method, limits and what was not measured are in [the validation notes](docs/04-dogrulama.md) (Turkish).

## How a message travels

```mermaid
sequenceDiagram
    autonumber
    participant S as Sender
    participant C as Courier
    participant R as Recipient
    Note over S: seals the message for R<br/>and hides a receipt inside
    S-->>C: HELLO · I carry a message for tag T
    C-->>S: SCORE · I meet T's owner often
    S->>C: DATA · fountain packets and a share of the copies
    C-->>S: ACK · hand-over confirmed
    Note over C: walks across town,<br/>cannot open the envelope
    C-->>R: HELLO · I carry a message for tag T
    R-->>C: SCORE · that one is mine
    C->>R: DATA · fountain packets
    R-->>C: ACK · receipt
    Note over C: receipt checks out, copy dropped
```

Tag `T` changes daily and only the recipient's contacts can compute it. A stranger who claims "that one is mine" receives ciphertext and nothing else: without the receipt, couriers keep their copies.

## Run it

Node 24, no dependencies.

```bash
npm test          # 54 tests
npm run bench     # the measurement tables (a few minutes)
node src/cli.js   # chat over the local network
```

In the chat, `/id` prints your pairing code, `/add <name> <code>` adds a contact and `<name> <text>` sends. Run it on two machines on the same network, or twice on one machine with different profiles: `node src/cli.js a.json`.

Or skip the install and [run the simulation in your browser](https://kairodynedynamics.com/simulasyon.html).

## Where it stands

| | |
|---|---|
| ✅ | Courier routing rule, simulator and reproducible measurements |
| ✅ | Fountain codec, rotating identifiers, sealed envelopes, delivery receipts |
| ✅ | Envelope is standard Noise X (`Noise_X_25519_ChaChaPoly_SHA256`), byte-identical to a published test vector on JS, Kotlin and Swift |
| ✅ | Working node that chats over a local network |
| ✅ | Android app with Bluetooth LE transport, byte-compatible with the JS node; courier delivery verified on three emulators |
| ✅ | Swift core for iOS (`ios/`), byte-compatible with the JS and Kotlin nodes |
| ✅ | 55 tests in JS (attacks, real-world courier scenarios, Noise vector checks, emergency, announcement, authority-code and dashboard scenarios), 31 in Kotlin, 29 in Swift, 2 UI tests on iPhone and iPad |
| ✅ | Authority codes must be approved by a root key built into the app: a fake "new AFAD code" cannot redirect calls and locations ([setup](docs/07-kurum-kurulumu.md), Turkish) |
| ✅ | Emergency call screens on Android and iOS: tap the situation or just type it; GPS added; the call is kept until the authority confirms it |
| 🟨 | On-device Turkish triage (`triyaj/`): a character model for addresses (3.4 MB) and a Turkish ELECTRA encoder for the message-level decisions (23.5 MB, int8), both run offline on the phone. On phrasings it never saw the encoder ranks about 3% of life-threatening calls too low, so a typed call is never sent below urgency 2 ([measurements](triyaj/README.md), Turkish) |
| ✅ | Emergency relay on all three nodes: reports sealed to an authority key, carried by any phone, uploaded in the background by whichever phone has internet; the authority's receipt returns through the mesh. Proof of work and a quota bound forged emergency mail ([design](docs/05-acil-aktarim.md), Turkish) |
| ✅ | Authority announcements: Ed25519-signed, brought into the mesh by phones with internet, verified and passed on by every phone |
| ✅ | Authority server: reports log, dispatcher dashboard behind a token, announcement endpoints (`src/kurum.js`) |
| ✅ | Earthquake scenario simulation on the product's own node code (`sim/afet.js`): with the app on 10% of phones, 53% of calls from under the rubble reach the authority within 3 hours (today: 0%); [results](docs/06-deprem-simulasyonu.md), Turkish |
| ✅ | Battery-aware courier duty: below 10% battery or in power-saving mode a phone carries only its own mail (low battery verified on Android emulators) |
| ✅ | iOS app (SwiftUI + CoreBluetooth): builds and passes core and UI tests on iPhone and iPad simulators in CI; privacy manifest and encryption declaration for the App Store |
| ✅ | Carried calls survive the app being killed or the phone restarting (kept on disk, Android and iOS) |
| ✅ | Signed demo build for Android (not debuggable, https only, no test hooks); targets Android 16 (API 36) |
| ⬜ | Bluetooth between iPhones (simulators have no Bluetooth; needs real devices) |
| ⬜ | Field test on real phones |
| ⬜ | Independent security audit |

> [!WARNING]
> This is a research prototype. The envelope follows the Noise X pattern exactly and matches a published test vector, but the implementation has not been audited. Do not rely on it for safety.

## Repository layout

| Folder | What | Run |
|---|---|---|
| `src/` | JS reference node, crypto, fountain codec, authority server and CLI | `npm test` · `node src/kurum-cli.js` |
| `android/` | Android app and Kotlin core | `./gradlew testDebugUnitTest` · `bash android/acil-emulator-test.sh` |
| `ios/` | iOS app and Swift core (`KairoCore`) | `swift test` · `bash ios/test-linux.sh` |
| `triyaj/` | Triage model: data generator, training, measurement, phone export | `bash triyaj/calistir.sh hepsi` |
| `sim/` | Earthquake scenario on the product's own code | `bash sim/calistir.sh` · `node sim/rapor.js md` |
| `site/` | kairodynedynamics.com sources; numbers are read from the measurement files | `python site/yap.py` |
| `docs/` | Design, validation, emergency relay, earthquake simulation, authority setup (Turkish) | |
| `.githooks/` | Commit guards: no keys, secrets or closed material; what is shared is in [PAYLASIM.md](PAYLASIM.md) | `git config core.hooksPath .githooks` |

## Documents

In Turkish: [Bitchat research](docs/01-bitchat-arastirmasi.md) · [Design](docs/02-tasarim.md) · [Validation](docs/04-dogrulama.md) · [Emergency relay](docs/05-acil-aktarim.md) · [Earthquake simulation](docs/06-deprem-simulasyonu.md) · [Authority setup](docs/07-kurum-kurulumu.md) · [Triage model](triyaj/README.md)

## Pilot partners

We are looking for one disaster-response, operator or event app to field-test with. [Open a pilot enquiry](https://github.com/kairodynedynamics/kairo-mesh/issues/new?title=Pilot%20enquiry).

## What you can see, what is not published

| Source available in this repository | Not published |
|---|---|
| Protocol and encryption cores (JS, Kotlin, Swift), Android and iOS apps | Root keys and authority keys: never in any repository |
| Reference authority server and dashboard, setup tool | Enterprise dashboard (maps, users and roles, audit log), AFAD / disaster-unit integration adapters, authority-specific builds |
| Earthquake simulation, synthetic triage data generator, triage model and its measurements | Real help messages and their labels (personal data, KVKK) |
| Tests, documents, website sources' numbers | Contracts and business documents |

Everything a phone runs, and everything needed to check how a call is protected, can be read and audited. Security rests on keys, not on hidden code.

## Licence

**Source-available, not open source.** The [KairoMesh Source-Available License](LICENSE) lets anyone read the code, audit its security, reproduce the tests and measurements, and use it for personal learning or academic research. An organisation may evaluate it internally for up to 90 days.

Everything else needs a written licence from Kairodyne Dynamics: production use, commercial use, use by any company or public authority, redistribution, publishing modified versions, embedding it in another app or service, or hosting it for others. Authority licences and SDK licences are available: emre@kairodynedynamics.com

Code published here up to 1 December 2026 under AGPL-3.0 stays under that licence for copies obtained then; every later change is under the new licence.

Contributions are welcome under the terms in [CONTRIBUTING.md](CONTRIBUTING.md).
