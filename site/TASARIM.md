# Kairodyne Dynamics — site tasarım sistemi (v2, koyu)

*30 Kasım 2026. Referanslar gerçek tarayıcıda incelendi (Playwright, 1440 px): önde gelen yapay zekâ ve yazılım
şirketlerinin koyu temalı siteleri. Ölçülen değerler aşağıda.*

## Referanslardan çıkan ortak dil

| | Referans A (sıcak koyu, serif) | Linear | Vercel | Bizde |
|---|---|---|---|---|
| Zemin | #FAF9F5 / koyu #141413 (sıcak) | #08090A | #000 | **#090C0E** (hafif yeşil-mavi soğuk siyah) |
| Başlık | serif, 52–56 px, ağırlık 400–500 | Inter 64 px, 510, harf aralığı −1,4 px | Geist 64 px, −3,8 px | Inter, en çok 72 px, 640, **−0,045 em** |
| İkinci ton | gri gövde metni | başlığın devamı gri (#8A8F98) | gövde 24 px gri | **iki tonlu başlık**: `<span class="soluk">` |
| Düğme | hap (999 px), 13 px | hap, beyaz dolgu birincil | ince | **hap, 44 px; birincil açık dolgu, ikincil 1 px çerçeve** |
| Gezinme | 13–15 px, gri, hap arka plan | 13 px gri, hap | 14 px gri | **14 px gri; üzerinde/seçili hap yüzey** |
| Yüzey | ince ayraçlar, büyük kart | %8 beyaz çizgi, 1 px bölmeli ızgara | ince çizgi | **%9 beyaz çizgi, 14–24 px köşe, 1 px bölmeli ızgara** |
| Etiket | — | monospace "FIG 0.1" | — | **monospace, büyük harf, başında 18 px vurgu çizgisi** |

## Kurallar

1. **Site her zaman koyu.** Açık tema yok; `color-scheme: dark`. Renkler yalnız `:root` değişkenlerinden gelir.
2. **Tek vurgu rengi:** `--vurgu` (#4FD1A1, sinyal yeşili). Kırmızı (`--acil`) yalnız acil ve afet anlamı taşıyan
   yerlerde, amber yalnız uyarı ve kurum için kullanılır.
3. **Hiyerarşiyi tipografi ve boşluk kurar,** kutu ve gölge değil. Başlıklar sıkı harf aralıklı ve büyüktür;
   gövde metni `--metin2`, ikincil bilgiler `--soluk` renktedir.
4. **İki tonlu başlık:** önce iddia (beyaz), sonra açıklayıcı devam (gri). Her bölümde en fazla bir kez.
5. **Düğmeler:** bir bölümde en fazla bir birincil düğme bulunur. Ok (→) yalnız sayfa değiştiren bağlantılarda kullanılır.
6. **Yüzeyler:** `.kart` (yüzey + ince çizgi), `.bolmeler` (çizgilerle bölünmüş ızgara), `.vitrin` (ürün sergisi;
   gerçek uygulama görseliyle). Soyut, yer tutucu bir görsel kullanılmaz.
7. **Hareket:** görününce yumuşak yükselme (`hareket.js`, `.acilir` sınıfını kendisi ekler: elle yazmayın; seçici
   listesinde olmayan bir öğe için `data-goster` kullanın). `prefers-reduced-motion` her zaman geçerlidir.
8. **Rakam ancak ölçümden gelir.** Bkz. `PAYLASIM.md` ve `docs/04-dogrulama.md`.

## Sayfa yapısı

- `/` Kairodyne Dynamics (şirket): açılış → ürün vitrini → ilkeler → sırada → kapanış.
- `/kairomesh` ve diğer KairoMesh sayfaları: üst çubukta `Kairodyne Dynamics / KairoMesh` hiyerarşisi ve
  KairoMesh'in kendi menüsü. Uygulamanın ve mağazaların bağlandığı adresler (gizlilik, `/operator`) değişmez.
- Yeni bir ürün eklenirse: `yap.py` içinde kendi sayfa listesiyle, şirket sayfasına bir `.vitrin` ile.

## Bileşen sınıfları

`.acilis` (koyu açılış, ağ animasyonu) · `.duyuru` (başlık üstü hap bağlantı) · `.etiket` · `.lede` ·
`.dugme.birincil` / `.dugme.hayalet` · `.kart` · `.izgara` · `.bento` · `.bolmeler` · `.vitrin` + `.telefonlar` ·
`.rozetler` · `.tablo` · `.kapanis`

## Denetim

`python site/yap.py && python site/onizle.py` çalıştırın. Araç; masaüstü, telefon (390 px) ve hareketi azaltılmış
görünümlerin ekran görüntülerini alır, yatay taşmayı ve konsol hatalarını bildirir. Çıktı "sorun yok" olmalıdır.
