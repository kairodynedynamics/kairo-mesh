# Kurum kurulumu: anahtarlar, onay ve başvuru sunucusu

> Kurumun günlük işi için panelli Merkez sunucusu (hesaplar, il panelleri, ÇİM, harita, yedek) ayrı bir programdır ve
> kuruma kurulum paketiyle verilir; bu depoda yer almaz. Buradaki `kurum-cli.js sunucu`, protokolün sayfasız başvuru
> sunucusudur: deneme ve bütünleştirme içindir.

Bu belge, KairoMesh'i kendi anahtarı ve sunucusuyla işletecek kurum (il afet birimi, belediye, pilot ortağı) içindir. Özel anahtarlar kurumun bilgisayarında üretilir ve oradan çıkmaz; Kairodyne Dynamics çağrı içeriğine erişemez.

## Gerekenler

- Yurt içinde bir sunucu (sanal makine yeterli), Node.js 24 (testler bu sürümle koşar).
- Bir alan adı ve TLS sertifikası. Sunucunun önüne ters vekil sunucu (nginx ya da Caddy) konur; uygulama HTTPS üzerinden bağlanır.

## 1. Anahtar üretimi (bir kez)

```bash
node src/kurum-cli.js anahtar /guvenli/klasor https://acil.kurum.gov.tr
```

Komut `kurum-anahtar.json` dosyasını yazar (yalnız sahibi okuyabilir) ve onaysız kodu basar. Dosya şifreli bir ortamda yedeklenmelidir: kaybolursa yeni anahtar ve yeni kod gerekir; eski koddaki telefonların çağrıları açılamaz. Mevcut bir anahtarın üzerine yazılmaz.

## 1b. Kök onayı (yetkili makam)

Telefon, uygulamaya gömülü bir **kök anahtarın** onaylamadığı kurum kodunu kabul etmez. Bu olmasaydı "AFAD'ın yeni kodu" diye sahte kod yayan biri, o kodu giren telefonların çağrılarını ve konumlarını kendine yönlendirebilir ve o telefonlara sahte imzalı duyuru (ör. yanlış toplanma alanı) gönderebilirdi.

```bash
node src/kurum-cli.js kok /cevrimdisi/kok                                  # bir kez; yalnız yetkili makam
node src/kurum-cli.js onayla /cevrimdisi/kok /guvenli/klasor "AFAD Hatay"   # her kurum için
```

- `kok` komutu kök anahtarı üretir ve uygulamaya gömülecek açık anahtarı basar. Özel anahtar **çevrimdışı** bir makinede (tercihen donanım güvenlik modülünde) tutulur; elinde olan, telefonların güveneceği kurum kodu üretebilir.
- `onayla` kurumun açık anahtarlarını, sunucu adresini ve adını kökle imzalar. Onaylı kod `kurum-anahtar.json` içine de yazılır ve sunucu açılırken basılır.
- Telefon kodu kaydedince ekranda kurumun adını gösterir ("Çağrılarınız şu kuruma gider: AFAD Hatay").
- Uygulamanın mağaza sürümü yalnız üretim kökünü kabul eder. Hata ayıklama sürümü ayrıca `test/kok-test` kökünü kabul eder; o kökün özel anahtarı depoda açıktır ve yalnız test içindir.
- Uygulama birden çok kökü kabul edebilir: AFAD ve 112 kendi köklerini ayrı tutabilir.

## 2. Sunucuyu çalıştırma

```bash
KURUM_PANO_ANAHTARI='<uzun rastgele değer>' node src/kurum-cli.js sunucu /guvenli/klasor 8080
```

- Çağrılar `/guvenli/klasor/cagrilar.jsonl` dosyasına eklenir; sunucu yeniden başlarsa geri yüklenir. Makbuz, çağrı diske kesin yazıldıktan sonra verilir. Çağrılar `KURUM_SAKLAMA_GUN` (30) gün sonra silinir.
- Çağrı listesi (JSON): `GET /v1/acil`, `Authorization: Bearer <anahtar>` başlığıyla. Anahtar adres çubuğunda kabul edilmez (tarayıcı geçmişine ve günlüklere sızardı).
- Duyuru yayımlama: `POST /v1/duyuru` (aynı anahtarla), gövdede en çok 600 baytlık metin. Duyuru kurumun imza anahtarıyla imzalanır, 12 saat geçerlidir.
- Telefonların kullandığı uçlar herkese açıktır: `POST /v1/acil` (zarf yükleme) ve `GET /v1/duyuru`. Zarf iş kanıtı taşımıyorsa, kuruma ait değilse ya da değiştirilmişse reddedilir. Saati tutmayan zarf reddedilmez, işaretlenir.

Sistem hizmeti olarak çalıştırmak için (systemd):

```ini
[Service]
Environment=KURUM_PANO_ANAHTARI=<değer>
ExecStart=/usr/bin/node /opt/kairo-mesh/src/kurum-cli.js sunucu /guvenli/klasor 8080
Restart=always
User=kairo
```

## 3. Telefonlara dağıtım

- Kurum adına derlenen uygulamada kurum kodu gömülü gelir. Uygulamada kod girme alanı yoktur: kullanıcı başka bir koda kandırılamaz.
- Kod beş parçadır: mühür anahtarı, imza anahtarı, sunucu adresi, kurum adı ve kök imzası. Kodun kendisi gizli değildir; gizli olan, sunucudaki `kurum-anahtar.json` dosyası ve kök anahtardır.
- Kod yalnızca kurumun resmî kanallarından (resmî site, e-Devlet, SMS kısa numarası) duyurulmalıdır. Kök onayı sahte kodu reddeder, ama kullanıcıları da sahte uygulamalara karşı uyarmak gerekir.

## 4. Doğrulama

Kurulumdan sonra bir telefonda acil çağrı gönderilir. Telefonun interneti varsa çağrı birkaç saniye içinde listede görünür, telefonda "Kurum çağrınızı aldı" yazar. İnternetsiz telefondan gönderilen çağrı, internetli bir telefonla karşılaşınca listeye düşer.
