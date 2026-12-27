# 08 — Acil ekran tasarımı: neler var, neler yok, neden?

KairoMesh yalnız **doğal afetler** içindir: deprem, sel, heyelan gibi, şebekenin gerçekten çöktüğü durumlar. Günlük acil durumlar için değildir; şebeke varken 112 aranır ve ekran bunu en üstte söyler.

Uygulamanın tek ekranı, enkaz altındaki bir kişi için tasarlandı. Bu kişi büyük olasılıkla şu durumdadır:
- Karanlıktadır; telefonu çatlak, pili azdır.
- Yaralıdır, tek eli kullanılmayabilir, panik içindedir.
- Yaşlı, çocuk ya da okuma yazması zayıf olabilir.

Her karar bu kişiye göre verildi. Kod: `android/.../MainActivity.kt`, `ios/App/Sources/KairoMeshApp.swift` (iki platformda aynı ekran).

## 1. Tek ekran, tek iş (0.9.0)

Ekranın iki yüzü vardır ve aynı anda yalnız biri görünür:

- **Çağrı yazma:** "Ne oldu?" sorusu, altı büyük düğme, bir yazı alanı. Kişi sayısı ve "Aranızda var mı?" ancak bir durum seçilince ya
  da yazı yazılınca açılır.
- **Çağrı izleme:** dört adım (çağrı yolda, kurum aldı, ekip yolda, ekip arıyor), ne olduğu bir cümleyle, kurumdan gelen mesajlar.

Altta **kaybolmayan tek bir ana düğme** vardır; o anda yapılacak tek işi yazar. Göndermeden önce düğmenin üstünde ne gideceği tek
satırda durur: "Enkaz altındayım · 3 kişi · bebek · konumunuz". Bir sorun varsa en önemlisi tek kartta, onu çözen tek düğmeyle görünür.

## 2. Seçenekler

| Seçenek | Karar | Gerekçe |
|---|---|---|
| Enkaz altındayım, Yaralı var, Yangın / gaz, Başka afet acili | **Büyük kırmızı düğme** | Hayati durumlar. Tek dokunuş yazmaktan hızlıdır, yazım hatası olmaz. "Başka afet acili" listede olmayanlar içindir (sel, heyelan, mahsur kalma). |
| Barınak, yiyecek / su | **Büyük sarı düğme** | Acildir ama kurtarma değildir; kurum bunları ayrı birime verir. |
| Güvendeyim | **Yeşil düğme**, tek dokunuş | Kurtarma ekiplerinin yükünü azaltır. Bekleyen yardım çağrısının yerine geçer; yanlışlıkla basıldıysa "Geri al · hâlâ yardım gerekiyor" önceki çağrıyı hemen yeniden gönderir. |
| Kişi sayısı | +/− düğmeleri, "?" = bilmiyorum | Klavye açmak panikte zordur. Boş bırakılabilir. |
| Aranızda var mı: bebek, çocuk, yaşlı, yaralı, hamile, engelli | Çok seçimli düğmeler | Kurum ekip ve ekipmanı buna göre seçer. |
| Serbest metin | İsteğe bağlı | Adres, kat, ayrıntı. Kuruma olduğu gibi gider, görevli okur. Yalnız yazmak da yeterlidir. |
| Konum | Otomatik (izin verildiyse) | GPS internet istemez. Gecikirse çağrı bekletilmez; daha iyi konum sonradan eklenir. |
| Fotoğraf, ses kaydı | **Yok** | Bluetooth ağı küçük paketler taşır; fotoğraf çağrıyı saatlerce geciktirir ve pili tüketir. |
| Kan grubu, hastalık, kimlik numarası, ad soyad | **Yok** | Kişisel veri; kurtarmayı hızlandırmaz, sızma riski taşır. İsteyen yazıya ekler. |
| Çoklu dil | Sonraki sürüm | İlk sürüm Türkçe. |

## 3. Ekran hiçbir zaman olduğundan fazlasını söylemez

- Çağrı yoldayken "gönderildi" yazmaz: "telefonunuzda bekliyor", "telefondan telefona taşınıyor" ya da "kuruma gönderiliyor".
- "Kurum aldı" yalnız kurumun makbuzu gelince, "ekip yolda" ve "ekip arıyor" yalnız kurumun imzalı yanıtı gelince görünür.
- Seçilen düğme dolar ve "✓ Seçildi. Kaldırmak için yine dokunun." yazar. Ekran okuyucu her seçimi okur.

## 4. Gerçek dünya senaryoları

| Senaryo | Ne olur |
|---|---|
| Yanlış düğmeye dokundu | Aynı düğmeye tekrar dokunur; seçim kalkar. Başka bir düğmeye dokunursa seçim ona geçer (tek seçim). |
| Gönder'e yanlışlıkla bastı | 5 saniyelik tam ekran geri sayım çıkar; opak katmanda büyük bir halka içinde saniye sayılır; büyük **İptal et** düğmesi hiçbir şey göndermeden kapatır. |
| Gönderdi, sonra vazgeçti ya da kurtarıldı | "Yanlışlıkla gönderdim · yardım gerekmiyor" düğmesi tek dokunuşla, beklemeden kuruma düzeltme gönderir. Kurum panosunda çağrı "gönderen geri çekti" diye işaretlenir. Düzeltmenin kendisi yanlışsa **"Geri al"** çağrıyı hemen yeniden gönderir. |
| Düğmeye iki kez bastı | 10 saniye içindeki ikinci basış yeni çağrı açmaz; "Çağrınız zaten yolda" yazar. |
| Bluetooth kapalı | Çağrı kaydedilir; ekran Bluetooth'u açmasını ister. Açınca kendiliğinden gider. İnternet varsa Bluetooth olmadan da doğrudan kuruma gider. |
| Ekran açık kalsın mı? | Çağrı yazılırken ekran kararmaz. Çağrı gittikten 2 dakika sonra kararabilir (pil saatlerce yetmeli); sesli sinyal çalarken açık kalır. |
| Kurum kodu yok | Gönder'den önce açıkça söylenir; çağrı sessizce kaybolmaz. |
| Uygulama kapandı, telefon yeniden başladı | Telefonun kendi çağrısı ve başkaları için taşıdığı çağrılar diske yazılıdır; yeniden açılınca kaldığı yerden taşınır. Hazırlanırken (birkaç saniye) kapanan çağrı da açılınca bir kez gönderilir. Ağ telefonla birlikte kendiliğinden başlar (Android). |
| Kurum bir gün içinde almadı | Çağrı 6 saatte bir yeniden gönderilir; ağ zarfları bir gün sonra siler. |
| Karanlık, ekran kararıyor | Çağrı yazılırken ekran kararmaz; çağrı gittikten 2 dakika sonra kararabilir, dokununca yine 2 dakika açık kalır. |
| Kurtarıcılar yakında ama göremiyor | **Sesli sinyal**: yüksek perdeden, aralıklı bir düdük sesi (3,1 kHz), sessiz kipte de çalar. |

## 5. Tema

- **Zemin:** Açık gri bir geçiş (#F2F2F7'den #E4E4EA'ya), üzerinde çerçevesiz beyaz kartlar.
- **Yazı:** Neredeyse siyah (#1C1C1E), ikincil yazı #48484A (beyaz kartta 9:1). Çatlak ya da kısık ekranda okunur. Yazı büyütülünce düğmeler uzar, yazı kesilmez.
- **Dokunma geri bildirimi:** Her düğme basılınca %96'ya küçülür ve yaylanarak geri döner. Seçimde, gönderirken ve iptalde kısa titreşim olur. Telefonda hareket azaltma açıksa animasyonlar kapanır.
- **Neden ne çok açık ne çok koyu:** Saf beyaz karanlıkta göz alır. Koyu tema güneşte ve kısık parlaklıkta okunmaz.
- **Renk kullanımı:** Kırmızı yalnızca acil öğelerde, yeşil yalnızca olumlu durumlarda (internet var, kurum aldı) kullanılır.
- **Boyutlar:** Düğmeler en az 56 dp, dokunulan her alan en az 48 dp, büyük durum düğmeleri 100 dp. Yazılar 15–26 sp.
