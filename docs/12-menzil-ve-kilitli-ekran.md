# Menzil, kilitli ekran ve yeni sinyal yolları

*30 Kasım 2026. Araştırma, yapılan geliştirme, saha test protokolü ve yol haritası. Gerçek cihazda henüz ölçülmedi;
buradaki menzil rakamları üretici belgelerinden ve geliştirici raporlarındandır.*

## 1. Fiziksel sınırlar (değişmeyecek olanlar)

- **Telefon yalnızca açık olan radyolarla konuşabilir.** Bluetooth, Wi-Fi ve hücresel radyo kapalıysa telefondan
  hiçbir şey çıkmaz. Android 13+ ve iOS'ta uygulamalar radyoları kendileri açamaz, yalnızca kullanıcıdan isteyebilir.
- **Uygulamaların kullanamadığı radyolar:** hücresel cihazdan cihaza (LTE Direct/sidelink), uydu SOS (iPhone 14+,
  Pixel 9+) ve Apple/Google'ın "Bul" ağları üçüncü taraf uygulamalara açık değildir. Bunlar ancak kullanıcının elle
  başlattığı sistem özellikleridir.
- **Bütün alışveriş mühürlüdür.** Yeni yollardan geçen içerik değişmez: yardım çağrısı kurumun anahtarına mühürlü
  zarftır ve yalnızca kurum açabilir; kişiden kişiye mesaj alıcının anahtarına mühürlüdür. Radyo yayınlarında
  yalnızca hizmet kimliği ve 15 dakikada bir değişen rastgele sayı bulunur.

## 2. Seçenekler: ne kazandırır, ne bedeli var?

| Yol | Menzil (beklenen) | Kim kullanabilir | Elle işlem | Durum |
|---|---|---|---|---|
| BLE, yüksek verici gücü | Bugünkü ~30–80 m'nin üstü (yayın gücü ortadan en yükseğe) | Herkes | Yok | **Yapıldı** |
| BLE 5 uzun menzil (Coded PHY, S=8) | Üretici belgelerine göre 1M'nin ~4 katı; iç mekânda kazanç az olabilir | Destekleyen Android'ler (iOS 14'ten beri yok) | Yok | **Yapıldı** (otomatik, desteklenmiyorsa atlanır) |
| iBeacon ile kilitli iPhone'u uyandırma | Bluetooth menzili | Android → iPhone; iPhone "Her zaman" konum izni vermeli | Bir kez izin | **Yapıldı** (iOS tarafı yerelde derlenemedi, CI'da derlenmeli) |
| Wi-Fi Aware (NAN) | Wi-Fi menzili, yüksek bant genişliği | Android ↔ Android otomatik; iOS 26 ise önce elle eşleştirme istiyor | Android'de yok | Tasarlandı, sırada |
| Wi-Fi Direct hizmet keşfi | Wi-Fi menzili | Android | Bağlantı kurmak onay isteyebilir | Değerlendirilmedi (Aware daha uygun) |
| Akustik işaret (18–20 kHz, hoparlör/mikrofon) | Birkaç metre; enkazdan geçişi bilinmiyor | Herkes | Mikrofon izni | Araştırma (bkz. 5) |
| Sabit kurum röleleri (BLE + LoRa) | LoRa: kilometreler | Kurum kurar | Yok | Vizyon (bkz. 5) |

## 3. Yapılan geliştirme (Android ve iOS)

**Android (`BleTransport.kt`).** Tek yayın yerine en yüksek verici gücünde üç yayın açılıyor:

1. **Normal yayın:** bağlanılabilir; bütün telefonlar görür (iPhone'lar ve Bluetooth 5'siz Android'ler dahil).
2. **Uzun menzil yayını (Coded PHY):** radyo destekliyorsa açılır. Tarama da uzun menzil yayınlarını duyacak şekilde
   genişletildi; uzun menzil yayınıyla bulunan telefona uzun menzil bağlantısı kurulur.
3. **iBeacon:** veri taşımaz; kilitli ya da kapatılmış iPhone'u uyandırmak içindir.

Aynı telefonun iki yayını iki ayrı Bluetooth adresiyle duyulduğundan, yayınlara 15 dakikada bir değişen rastgele
4 baytlık bir sayı eklendi; tarayıcı aynı telefona iki kez bağlanmaz. Sayı adresle birlikte değiştiği için telefonu
izlemeye yaramaz. Saha ölçümü için her bağlantı şu biçimde günlüğe yazılır:
`connecting <adres> phy=uzun|normal rssi=<dBm>` ve `peer ready <adres> phy=…`.

**Bağlantı sırası (Android ve iOS, 0.8.0).** Telefon en çok 7 bağlantı tutar. Hepsi doluyken yeni bir telefon duyulursa, en az
bir dakikadır bağlı ve gönderecek bir şeyi kalmamış en eski bağlantı yerini ona bırakır, iki dakika sonra yeniden sıraya
girer. Önceden kalabalık bir toplanma alanında telefon hep aynı yedi telefonla konuşuyordu; yedi sessiz sahte cihaz da onu
ağdan ayırabiliyordu. Günlük satırı: `rotate`. Gerçek cihazda henüz ölçülmedi.

**iOS (`KairoMesh.swift`, `BleTransport.swift`).** "Kullanırken" izninden sonra bir kez "Her zaman" konum izni istenir.
İzin verilirse iOS, KairoMesh iBeacon'ı yakına geldiğinde uygulamayı uyandırır. Bu, ekran kilitliyken ve iOS
uygulamayı sonlandırdıktan sonra da geçerlidir; kullanıcının uygulamayı elle kapatması hariç. Uygulama taramayı
tazeler ve iOS'un verdiği kısa sürede mesaj alışverişi yapar (günlük: `UYANDI_YAKIN`). Konum kaydedilmez ve
gönderilmez.

**Değişmeyen sınır:** iki kilitli iPhone birbirini Bluetooth'la bulamaz; iOS arka plandaki yayını yalnızca Apple'ın
"taşma" alanına koyar. Arada bir Android telefon ya da kurum rölesi olmalıdır.

## 4. Ekran kilitliyken: platform durumu

| | Android | iOS |
|---|---|---|
| Taşıma sürer mi? | Evet: ön plan servisi + Doze'da uyanma alarmı (~9 dk'da bir) | Evet, sınırlı: arka plan Bluetooth modu + durum geri yükleme |
| Kilitliyken anahtarlar | Erişilebilir | Anahtar zinciri `AfterFirstUnlock`: ilk kilit açmadan sonra erişilebilir |
| Kilitliyken keşif | Düşük güçte tarama (birkaç saniye gecikme) | Seyrek; iBeacon uyandırması ile hızlanır (yeni) |
| Bilinen risk | Xiaomi/Samsung gibi üreticilerin pil tasarrufu servisi öldürebilir | Kullanıcı uygulamayı elle kapatırsa iOS uyandırmaz; iOS 26'da uyandırmanın güvenilirliği tartışmalı |

## 5. Vizyon: sınırları zorlayan yol haritası

Önem sırasıyla. Her madde bir saha ölçümüyle doğrulanmadan iddia edilmez.

1. **Kurum röle istasyonları.** Toplanma alanlarına, muhtarlıklara ve okullara güneş panelli küçük düğümler kurulur
   (nRF52840/ESP32: uzun menzil Bluetooth + LoRa, cihaz başına birkaç düzine dolar). Düğümler:
   - iBeacon yayınlayarak çevredeki kilitli iPhone'ları uyandırır,
   - mühürlü zarfları telefonlardan toplar,
   - LoRa ile kilometrelerce öteye, kurum merkezine taşır.

   Zarflar mühürlü olduğundan düğüm çalınsa bile içerik açılamaz. Etkisi en büyük adım budur.
2. **Hareketli kuryeler.** Ambulans, itfaiye ve AFAD araçlarına araç aküsüyle çalışan, yüksek kazançlı antenli düğüm
   takılır; uydu ya da LTE bağlantısı varsa yükleme yapar. Araç bir mahalleden geçerken bütün zarfları toplar.
3. **Drone kurye.** Enkaz bölgesi üzerinde uçan bir drone'a takılan uzun menzil düğümü, görüş hattı sayesinde yerdeki
   telefonlara binalar arasından çok daha uzaktan ulaşır; bir mahalleyi dakikalar içinde tarar.
4. **Enkaz bulucu.** Kurtarıcı modunda telefon, enkaz altındaki telefonun yayınının sinyal gücünü "sıcak-soğuk"
   göstergesi olarak gösterir; çağrı kimliği yayında olduğu için doğru kişiye yönlendirir. Mevcut yayınla yapılabilir.
5. **Wi-Fi Aware.** Android'ler arasında Bluetooth'tan çok daha yüksek bant genişliği; ses kaydı ve fotoğraf için.
6. **LoRa eşlenik cihaz.** Kurtarma ekipleri ve muhtarlar için cebe sığan, telefona Bluetooth ile bağlanan LoRa cihazı
   (Meshtastic donanımlarıyla uyumlu olabilir).
7. **Akustik işaret.** Telefon hoparlöründen insanın duymadığı yüksek frekansta kısa, kodlu işaret; kurtarıcı telefonu
   mikrofonla duyar. Enkazdan geçişi bilinmiyor, önce laboratuvar ölçümü gerekir.
8. **Uydu yönlendirmesi.** Telefonun sistem uydu SOS özelliği varsa (iPhone 14+, bazı Android'ler) uygulama,
   kullanıcıya kısa çağrı metnini hazırlayıp yolu gösterir. Otomatik gönderim mümkün değildir.

## 6. Saha test protokolü (ilk tatbikat)

**Cihazlar:** en az 3 Android (biri Samsung, biri Xiaomi, en az biri uzun menzil destekli: günlükte
`uzun_menzil=true`) ve 2 iPhone (biri iOS 18, biri iOS 26).

| # | Deney | Ölçüt | Günlük satırı |
|---|---|---|---|
| 1 | Açık alanda iki Android, 10 m adımlarla uzaklaşma | Bağlantının koptuğu mesafe, normal ve uzun menzil ayrı ayrı | `connecting … phy= rssi=` |
| 2 | Aynı deney, bina içi ve bina arası | Duvar başına kayıp | aynı |
| 3 | Android ekran kilitli, 30 dk bekleme, sonra çağrı | Çağrının taşınması, gecikme | `peer ready`, acil teslim |
| 4 | iPhone kilitli ve uygulama arka planda; yanına Android getirilir | Uyanma süresi, uyanma oranı (20 deneme) | `UYANDI_YAKIN` |
| 5 | Deney 4, iPhone yeniden başlatıldıktan sonra (bir kez kilit açılmış) | Aynı | aynı |
| 6 | İki kilitli iPhone, arada Android yok | Beklenen: bulamazlar (sınırın doğrulanması) | — |
| 7 | Samsung/Xiaomi, ekran kilitli, 2 saat | Servisin hayatta kalması, pil tüketimi | `AG yakin=` |

Sonuçlar `docs/04-dogrulama.md`'ye eklenmeden siteye ya da sunuma menzil rakamı yazılmaz.

## Kaynaklar

- Coded PHY menzili: [TI BLE5 yığını kılavuzu](https://software-dl.ti.com/lprf/simplelink_cc26x2_latest/docs/ble5stack/ble_user_guide/html/ble-stack-5.x/phy-coded.html);
  iOS 14'te kaldırılması: [Apple geliştirici forumu](https://www.developer.apple.com/forums/thread/665542);
  Android cihaz farklılıkları: [Nordic DevZone](https://devzone.nordicsemi.com/f/nordic-q-a/70038/android-nrf-connect---proper-indication-of-coded-phy-support/287438),
  [Google hata kaydı](https://issuetracker.google.com/issues/148487283)
- iOS arka plan yayını ve taşma alanı: [Apple Core Bluetooth arka plan belgesi](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html),
  [forum](https://developer.apple.com/forums/thread/814450)
- iBeacon ile uyandırma: [forum, iOS 18'de 50 denemede 43–44 başarı](https://developer.apple.com/forums/thread/815618),
  [iOS 26 raporu](https://developer.apple.com/forums/thread/826964)
- Wi-Fi Aware: [Android belgesi](https://developer.android.com/develop/connectivity/wifi/wifi-aware);
  iOS 26 eşleştirme zorunluluğu: [Apple forumu](https://developer.apple.com/forums/thread/790195),
  [heise](https://www.heise.de/en/news/Peer-to-peer-WLAN-by-order-of-the-EU-Apple-integrates-Wi-Fi-Aware-10446649.html)
