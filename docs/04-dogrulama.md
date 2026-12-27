# Doğrulama

Tekrar üretmek için: `npm test` ve `npm run bench` (Node 24, bağımlılık yok); Android tarafı için `android/` altındaki betikler. Yönlendirme rakamları **simülasyondur**; gerçek telefonla saha testi yapılmadı, Bluetooth yalnız Android emülatörlerinin sanal radyosunda denendi.

## Yöntem

- "Bitchat kuralı", Bitchat kodunun kendisi değil; whitepaper'daki kurye parametrelerinin (bütçe 4, tavan 8, yarısını devret) benim yeniden uygulamamdır.
- Her politika aynı tohumla aynı hareket ve aynı mesaj trafiği üzerinde koşar. 20 tohum, ortalama ± standart sapma.
- Hareket modeli: 80 kişi, 6 mahalle; kişi zamanının %80'ini kendi mahallesinde, %15'ini düzenli gittiği ikinci yerde geçirir. Menzil 30 m, yürüme hızı 1–1,5 m/sn. İlk saat ısınma, 300 mesaj, 3 saat ömür.
- Tek ayarlanan parametre (odaklanma eşiği 0,3) ayrı tohumlarda (101–110) seçildi, sonuçlar 1–20 tohumlarında raporlandı.

## Sonuç 1: kurye yönlendirme

L = bir mesajın aynı anda depolanan en çok kopya sayısı.

### 80 kişi, 2×2 km

| Politika | Teslim oranı | Medyan gecikme (dk) | İletim / mesaj |
|---|---|---|---|
| Bitchat kuralı (spray-and-wait, L=4) | %89,8 ± 4,2 | 33 | 2,9 |
| **Kairo, L=4** | %99,5 ± 0,7 | 34 | 5,7 |
| spray-and-wait, L=8 (Bitchat üst sınırı) | %97,5 ± 1,6 | 27 | 6,4 |
| **Kairo, L=8** | %100,0 ± 0,1 | 28 | 10,2 |
| spray-and-wait, L=16 | %99,8 ± 0,2 | 24 | 12,4 |
| Salgın (teorik tavan) | %100,0 | 20 | 39,6 |

### Aynı nüfus, 4×4 km (daha seyrek)

| Politika | Teslim oranı | Medyan gecikme (dk) | İletim / mesaj |
|---|---|---|---|
| Bitchat kuralı (spray-and-wait, L=4) | %68,6 ± 7,7 | 60 | 2,9 |
| **Kairo, L=4** | %85,1 ± 8,0 | 68 | 5,8 |
| spray-and-wait, L=8 (Bitchat üst sınırı) | %85,1 ± 6,1 | 55 | 6,5 |
| **Kairo, L=8** | %94,1 ± 5,0 | 60 | 10,0 |
| spray-and-wait, L=16 | %95,2 ± 3,6 | 51 | 12,6 |
| Salgın (teorik tavan) | %100,0 | 44 | 40,6 |

**Dürüst okuma:**

- Bitchat'in varsayılan bütçesine karşı teslim oranı 10 ila 17 puan yüksek, ama iletim sayısı iki katı. Bu kazancın çoğu "daha çok çalışmaktan" geliyor.
- Adil karşılaştırma eşit maliyette yapılır: Kairo, **yarı sayıda depolanan kopyayla**, iki kat kopya kullanan spray-and-wait ile aynı teslim oranına %10–20 daha az iletimle ulaşıyor. Asıl kazanç depolama: kurye kutusu Bitchat'te kıt kaynak (40 yuva).
- Bedeli: medyan gecikme %5–25 daha uzun.
- Kazanç, insanların düzenli hareket ettiği varsayımına dayanır. Tamamen rastgele harekette (ör. ilk kez gidilen festival alanı) puanın bilgi değeri yoktur ve fark kapanır; bunu ölçmedim.

### Saldırıya dayanıklı kuralın bedeli

Aşağıdaki güvenlik testlerinden sonra düğüm kuralı sertleştirildi: puan yalnız kendi kişilerin için ve 0–3 arası verilir, yabancı en çok kopyaların yarısını alır, son kopya yalnız kişiye geçer, gönderici kendi son kopyasını hiç bırakmaz. Bu, simülasyonda sosyal trafikte (insanlar tanıdıklarına yazar) teslim oranını düşürdü; puana "alıcıyı tanıyorum" kanıtı eklemek kaybın çoğunu geri aldı.

| Kural (Kairo, sosyal trafik) | 2×2 km, L=4 | 4×4 km, L=4 | 2×2 km, L=8 | 4×4 km, L=8 |
|---|---|---|---|---|
| Sertleştirilmemiş | %99,4 | %88,8 | | |
| Sertleştirilmiş | %97,9 | %84,4 | | |
| **Sertleştirilmiş + tanıma kanıtı (uygulamadaki kural)** | **%99,5** | **%88,3** | **%100,0** | **%94,3** |

## Sonuç 2: parçalı aktarım

64 parça (~30 KB). Gönderilmesi/duyulması gereken paket sayısı: ortalama / %95'lik.

| Senaryo | Düz parçalar | Kairo kodlu parçalar |
|---|---|---|
| Tek gönderici, %10 kayıp, geri bildirimsiz | 145 / 212 | 73 / 79 |
| Tek gönderici, %30 kayıp, geri bildirimsiz | 260 / 382 | 94 / 105 |
| Tek gönderici, %50 kayıp, geri bildirimsiz | 441 / 677 | 131 / 152 |
| Koordinasyonsuz çoklu röle, kayıpsız | 304 / 453 | 66 / 69 |

**Dürüst okuma:** Kodlu parçalar 2 ila 4,6 kat daha az paketle tamamlanıyor ve kuyruk çok daha dar. Ancak karşılaştırma "geri bildirimsiz düz parça" ile yapıldı. Bitchat pratikte bağlı GATT hattında bağlantı katmanı onayı ve 15 saniyelik GCS eşitlemesi kullanır; gerçek fark bu yüzden daha küçük olur. Kodlamanın kesin üstünlüğü, geri bildirimin pahalı ya da imkânsız olduğu yerdedir: kısa temas pencereleri, yayın (broadcast) ve kurye üzerinden medya.

## Testler

`npm test`: 84 test, hepsi geçiyor (Noise X test vektörü, acil aktarım, ÇİM, saha kiti kodu, çökmeye dayanıklı kayıt ve kök onaylı kurum kodu testleri dahil).

- İşlev: fountain kodun 0–40.000 baytlık mesajları kayıp altında birebir geri kurduğu ve bozuk paketi reddettiği; kimliğin her 15 dakikada değiştiği ve yalnız anahtarla tanındığı; zarfı yalnız alıcının açtığı ve değiştirilen zarfın reddedildiği; birbirini hiç görmeyen iki kişi arasında kuryenin mesajı taşıdığı, içeriği okuyamadığı ve makbuzdan sonra kopyasını sildiği; 20 KB'lık mesajın %30 çerçeve kaybında ulaştığı; simülatörün belirlenimci olduğu.
- Gerçek dünya senaryoları (`test/scenarios.test.js`): iki kurye alıcıya aynı anda ulaşır (mesaj bir kez gösterilir, iki kurye de kopyasını siler); altı kişilik kalabalıkta kopyalar kuryeden kuryeye yayılır ve hepsi alıcının menzilindeyken mesaj yine bir kez ulaşır; ikinci kurye sonradan gelir; mesaj kuryeden kuryeye atlayarak ulaşır; alıcıyı hiç görmeyen kurye ve gönderici, teslim haberini başka bir kuryeden öğrenip kopyasını siler; tek kurye üç göndericinin postasını ve cevabı taşır; 24 saati geçen mesaj silinir; alıcı aktarımın ortasında uzaklaşır, kurye sonra tamamlar.
- Saldırı (`test/attacks.test.js`): her test, düğümün önceki bir sürümünde **işe yarayan** bir saldırıdır ve şimdi başarısız olduğunu doğrular.

| Saldırı | Önceki sürümde ne oluyordu | Kapatan değişiklik |
|---|---|---|
| İzleme | HELLO'daki mesaj kimlikleri kimlik değişse de aynıydı; cihaz bağlanabiliyordu | Her alan o anki geçici kimlikle körleştirilir |
| Kara delik | "Alıcıyı sık görüyorum" diyen sahte kurye göndericinin son kopyasını alıyordu | Puan yalnız kişilere; son kopya hiç bırakılmaz |
| Sahte onay | Devri dinleyen biri onay uydurup kuryeye kopya sildirebiliyordu | Onay, zarfın tamamına sahip olunduğunun kanıtını ister |
| Alıcı taklidi | "Alıcı benim" diyene kurye kopyasını siliyordu | Silme yalnız alıcının üretebileceği makbuzla |
| Depo doldurma | Yabancıların çöp zarfları kişilerin postasını siliyordu | Yabancılara deponun yarısı |
| Yarım aktarım doldurma | Tamamlanmayan aktarımlar yeni aktarımı engelliyordu | Yabancılara yarım aktarımların yarısı |
| Yük katlama | Tek sahte çerçeve yüzlerce gönderim tetikliyordu | Her 2 sn'de sınırlı SCORE/DATA bütçesi, mesaj başına tek servis |
| Eski mesaj | Bir günden eski ya da gelecekten gelen zarf teslim ediliyordu | Zarfın içinde mühürlü gönderim zamanı |
| Yeniden başlatma sonrası tekrar | Havadan kaydedilen çerçeveler, uygulama yeniden açılınca mesajı ikinci kez gösteriyordu | Teslim edilenler listesi diske yazılır (`delivered`) |
| Zaman damgası taşması (Kotlin) | Kötü niyetli bir kişi, "şimdi + 2^63" mühürlediğinde tazelik kontrolü taşıyor ve mesaj süresiz tekrar oynatılabilir oluyordu | Çıkarma yerine sınırlarla karşılaştırma; üç uygulamada da test |
| Teslim haberi taşma (makbuz seli) | Kuryeler makbuzu unutuyordu: gönderici ve diğer kuryeler teslim edilmiş mesajı taşımaya devam ediyor, teslimi yapan kurye mesajı geri alabiliyordu. Makbuzları teslim listesine eklemek ise yeni bir açık yaratıyordu: saldırgan kendi ürettiği 1000 makbuzla listeyi taşırıp eski bir mesajı ikinci kez teslim ettirebiliyordu | Kuryeler makbuzu ayrı, sınırlı bir listede tutar ve karşılaştıkları telefonlara iletir; kişinin kendi teslim listesi bu selden etkilenmez |
| Bedava acil çerçevesi | Kurumun etiketini herkes hesaplayabilir: tek paketlik sahte acil çerçeveler, kişiden ya da enkazdan gelmekte olan yarım aktarımı tablodan atıyordu | Kişiler, acil çağrılar ve yabancılar için ayrı yarım aktarım kotası; kota içinde en az paketi gelen çıkar |
| Kişi anahtarı enjeksiyonu (Android) | Dışa açık ana ekran, test için konan `add` alanını her uygulamadan kabul ediyordu: telefondaki herhangi bir uygulama "bora"nın anahtarını kendi anahtarıyla değiştirip Bora'ya giden mesajları okuyabilirdi | Bu alanlar yalnız hata ayıklama (debug) sürümünde kabul edilir; yayın sürümünde emülatörde denendi, reddedildi |

## Android

`android/` altında protokolün Kotlin sürümü, gömülebilir kütüphane (`kairomesh`) ve uygulama (`app`) (minSdk 29: Android 10 ve üstü). Derleme Windows'ta Gradle 8.9, AGP 8.9.1, JDK 17 ile.

- **Birlikte çalışma:** `./gradlew testDebugUnitTest`, 52 test. JavaScript'in ürettiği test vektörleri (zarf, kimlik, fountain paketleri) Kotlin'de birebir aynı çıkar; Kotlin'in mühürlediği zarfı JavaScript açar (`node android/interop-check.mjs`). İki düğüm aynı ağda konuşabilir.
- **Düğüm:** kurye senaryosu, iki kuryenin aynı anda teslimi, teslim haberinin göndericiye ve diğer kuryeye ulaşması, rastgele çerçeve dayanıklılığı ve yeniden başlatma sonrası tekrar saldırısı Kotlin'de de test edilir.
- **Art arda dokunuşlar (`MeshServiceTest`, 0.9.1):** servisin kendisi benzetilmiş bir Android'de sınanır. Önceki sürümde yanlışlıkla basılan "Güvendeyim"den sonraki 10 saniye içinde yapılan yardım çağrısı gönderilmiyor, ekran "zaten yolda" diyordu; test o sürümde başarısız olur.
- **Üç emülatörde uçtan uca:** `bash android/emulators.sh` üç sanal telefon açar, `bash android/emulator-test.sh` gerçek uygulamayı sanal Bluetooth (netsim) üzerinden sınar:
  1. Ali ve Bora açıkken doğrudan mesaj ulaşır.
  2. Bora kapalıyken Ali mesajı Kurye'ye bırakır, Ali kapanır, Bora açılır: mesaj Kurye üzerinden ulaşır, Kurye makbuzla kopyasını siler ve mesajı hiçbir zaman okuyamaz.
  3. Kurye ana ekrana döner ve Android arka plan süreçlerini öldürür (`am kill`): ağ ön plan servisinde (`MeshService`) çalıştığı için Kurye mesajı taşımaya devam eder.
  4. Telefonda saklanan özel anahtar şifrelidir: dışa aktarılamayan bir Android Keystore anahtarıyla AES-GCM ile sarılır; eski sürümlerin şifresiz anahtarı ilk açılışta taşınır.
  5. Pil: Kurye'nin pili %5'e indirilir (`dumpsys battery`): Kurye başkasının mesajını almaz; şarj normale dönünce yeniden taşır.
  Son çalıştırma: hepsi geçti.

## Pil ve günlük kullanım

Kurye olmak, telefonun sahibine fark ettirmeden yapılan bir iyilik olmalı. Ölçülen ve uygulanan:

| Konu | Önce | Şimdi |
|---|---|---|
| Her HELLO'da teslim kayıtlarını körleştirme (1000 kayıt) | 1,63 ms CPU, her komşu için her 2 sn'de | 0,11 ms: komşu başına önbellek, yeni makbuzda yenilenir |
| Yapılacak iş yokken uyanma | Her 2 sn | Yanında telefon yoksa ya da taşıdığı mesaj yoksa 10 sn; yeni komşu gelince hemen |
| Tarama ve yayın | Sürekli dengeli kip | Ekran kapalı, güç tasarrufu ya da düşük pilde düşük güç kipi (şarjdayken dengeli) |
| Bağlantılar | Görülen herkese, hızlı aralıkla | En fazla 7 bağlantı; boşta en yavaş bağlantı aralığı, aktarım sırasında hızlı |
| Düşük pil (%10 altı) ya da güç tasarrufu | Herkesin mesajını taşımaya devam | Başkasının mesajını almaz; kendi mesajını gönderir ve alır, elindekileri teslim eder; şarja takılınca yeniden taşır |

Gerçek telefonda pil yüzdesi olarak tüketim ölçülmedi; emülatörün pili gerçek değil.

## iOS

`ios/` altında protokolün Swift sürümü (`KairoCore`, Swift paketi). Apple cihazlarında CryptoKit'i, diğer sistemlerde aynı arayüzlü swift-crypto'yu kullanır; bu sayede çekirdek Mac olmadan da derlenip test edilir.

- Bu bilgisayarda: Windows içindeki Ubuntu'da (WSL) Swift 6.0.3, `D:\Android\swift` altında. Çalıştırma: `bash ios/test-linux.sh`.
- 35 test geçiyor (`bash ios/test-linux.sh`): JavaScript test vektörleriyle bayt bayt aynı çıktı, JavaScript'in mühürlediği zarfı açma ve JavaScript düğümünün mesajını alma; ters yönde JavaScript, Swift düğümünün çerçevelerini okur (`node android/interop-check.mjs ios/.build/interop-from-swift.json`). Kurye, iki kuryenin aynı anda teslimi, teslim haberinin yayılması, rastgele çerçeve (Swift'te dizi taşması çökme demektir, bu yüzden her uzunluk sınanır), yeniden başlatma sonrası tekrar ve zaman damgası taşması testleri.
- iPhone uygulaması (`ios/App`, SwiftUI + CoreBluetooth): Android ile aynı Bluetooth düzeni, kimlik Keychain'de (yalnız bu cihaz), teslim edilenler gösterilmeden önce kaydedilir.
- Bulut testi (`.github/workflows/ios.yml`; elle ya da sürüm dallarında): GitHub'ın macOS makinesinde çekirdek CryptoKit ile test edilir, uygulama derlenir ve **bir iPhone ile bir iPad simülatöründe** hem çekirdek testleri hem arayüz testleri koşar. Arayüz testi: durum seçimi ve geri alma, 5 saniyelik iptal, gönderme, geri çekme, en büyük yazı boyu; Apple'ın etiket ve dokunma alanı denetimi.
- Doğrulanmayan: iPhone'lar arası Bluetooth. iOS simülatörlerinde Bluetooth yoktur; gerçek iPhone gerekir.

## Doğrulanmayanlar

- Gerçek BLE davranışı: emülatörün sanal radyosu kayıpsız ve sınırsız menzilli; gerçek telefonlarda bağlantı süresi, arka plan kısıtları, pil tüketimi ve bant genişliği ölçülmedi.
- Arka plan çalışması emülatörde sınandı; üreticilerin agresif pil tasarrufu (Xiaomi, Samsung vb.) gerçek cihazda ayrıca denenmeli.
- Mesajı sessizce düşüren kurye engellenemez, yalnız etkisi sınırlanır: göndericinin kopyası kalır, diğer kopyalar başka kuryelerdedir.
- 7 atlama sınırı ve kutu kapasitesi simülatörde modellenmedi (tüm politikaları eşit etkiler).
- Güvenlik: bağımsız denetim yok.
