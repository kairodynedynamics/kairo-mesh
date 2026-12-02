"""KairoMesh resmî sitesini derler ve iki yayına yazar.

    python site/yap.py                # yalnız site/cikti/ altına derler
    python site/yap.py --yayinla      # + kairodynedynamics.com deposu ve HF Space klasörü

Kaynak: site/sayfalar/*.html (gövde), site/gelismeler.json (gelişmeler),
site/stil.css. Her sayfa aynı üst çubuk, alt bilgi ve SEO başlıklarıyla sarılır.

Yayın hedefleri:
- kairodynedynamics.com: Netlify'ın yayımladığı GitHub deposu (commit + push ayrı adım).
- HF Space: derlemenin birebir aynası (fazla dosya silinir, geçmiş tek commit'e indirilir).
İkisinde de yalnız bu sitenin dosyaları bulunur; eski projelerin adresleri 410 (kalıcı olarak kaldırıldı) döner ve
yayından sonra arama motorlarına IndexNow ile haber verilir.

Operatör demosu: site/operator-adres.txt varsa (kurum sunucusunun tünel adresi), /operator/* oraya aktarılır;
deneme sürümlerindeki kurum kodu https://kairodynedynamics.com/operator adresini taşır.
"""
import argparse
import html
import json
import os
import re
import shutil
import subprocess
from datetime import date
from pathlib import Path

KOK = Path(__file__).resolve().parent
CIKTI = KOK / "cikti"
URUN = KOK.parent
ALAN = "https://kairodynedynamics.com"
GITHUB_SITE = URUN / "yayin" / "kairodynedynamics.com"  # the published site repo, cloned here (git-ignored)

# (dosya, menü adı, başlık, açıklama). Şirket sayfaları: kökte Kairodyne Dynamics; ürün sayfaları: KairoMesh.
SIRKET = [
    ("index", "Kairodyne Dynamics", "Kairodyne Dynamics — altyapı çöktüğünde de çalışan teknoloji",
     "Kairodyne Dynamics, internet ve baz istasyonu olmadan da çalışan, şifreli ve denetlenebilir iletişim yazılımları geliştirir. İlk ürünü KairoMesh, doğal afette yardım çağrılarını telefondan telefona taşıyarak afet birimine ulaştırır."),
    ("basin", "Basın", "Basın odası — Kairodyne Dynamics",
     "KairoMesh basın bülteni (Türkçe ve İngilizce), ölçülmüş bilgilerden bilgi notu, logolar, uygulama görselleri ve basın iletişim formu."),
]
SAYFALAR = [
    ("kairomesh", "Genel bakış", "KairoMesh — şebeke çöktüğünde de yardım çağrısı kuruma ulaşır",
     "KairoMesh, telefonların internet ve baz istasyonu olmadan Bluetooth ile birbirinin şifreli mesajını taşıdığı yerli afet haberleşme sistemidir. Doğal afette yardım çağrısı, internete ulaşan ilk telefon üzerinden afet birimlerine iletilir."),
    ("nasil-calisir", "Nasıl çalışır", "Nasıl çalışır — KairoMesh",
     "Taşıyıcı seçimi, çeşme kodlu parçalı aktarım, Noise X şifreleme, taklit edilemez makbuz ve izlenemeyen cihaz kimliği."),
    ("acil-aktarim", "Acil aktarım", "Acil aktarım: şebekesiz telefondan kuruma — KairoMesh",
     "Yardım çağrısı kurum anahtarına mühürlenir, çevredeki telefonlarca taşınır ve internete ulaşan ilk telefon tarafından arka planda afet birimine iletilir."),
    ("dogrulama", "Doğrulama", "Ölçümler ve testler — KairoMesh",
     "Simülasyon yöntemi ve sonuçları, parçalı aktarım ölçümleri, Türkçe yardım mesajı anlamlandırma taban çizgisi, saldırı testleri ve platform testleri."),
    ("kurumlar", "Kurumlar için", "Kurumlar için: lisans ve pilot — KairoMesh",
     "Kamu kurumları, belediyeler, arama-kurtarma kuruluşları ve operatörler için lisans modeli, pilot süreci ve kamu taahhütleri."),
    ("simulasyon", "Simülasyon", "Deprem simülasyonu — KairoMesh",
     "4.000 kişilik deprem senaryosunda enkaz altından gelen çağrının kuruma ulaşma süresi; ayrıca tarayıcıda çalışan mahalle simülasyonu."),
    ("gelismeler", "Gelişmeler", "Gelişmeler — KairoMesh",
     "KairoMesh'in tarihli geliştirme kayıtları."),
    ("en", "English", "KairoMesh — when the network is down, the call for help still reaches the authority",
     "KairoMesh carries encrypted emergency calls from phone to phone over Bluetooth, with no internet or cell towers; the first phone that reaches the internet delivers them to the emergency authority."),
]
# Pages linked from the footer, not the menu (the app stores link to the privacy policy)
EK_SAYFALAR = [
    ("gizlilik", "Gizlilik", "Gizlilik ve KVKK aydınlatma metni — KairoMesh",
     "KairoMesh uygulaması hangi bilgiyi, ne zaman ve neden gönderir; çağrıyı kim görür, telefonda ne kalır, haklarınız."),
]
# Önceki dil modeli projesinin adresleri: 410 (kalıcı olarak kaldırıldı); arama motorları dizinden düşürür.
ESKI = ["modeller", "algoritma", "rla", "omniprint", "egitim", "asama", "haberler", "notlar", "rapor"]


def gelismeler_govdesi():
    kayit = json.loads((KOK / "gelismeler.json").read_text(encoding="utf-8"))
    surum = re.compile(r"^(\d+\.\d+\.\d+):\s*(.+)$")
    sonSurum = next((m[1] for e in kayit if (m := surum.match(e["baslik"]))), "")
    ay_once, govde, gorulen = None, [], set()
    for i, e in enumerate(kayit):
        y, a, _ = e["tarih"].split("-")
        ay = f"{AYLAR[int(a) - 1]} {y}"
        if ay != ay_once:
            if ay_once:
                govde.append("</div></section>")
            govde.append(f'<section class="gl-ay"><h2 class="gl-ay-ad">{ay}</h2><div>')
            ay_once = ay
        m = surum.match(e["baslik"])
        baslik = m[2][:1].upper() + m[2][1:] if m else e["baslik"]
        cip = (f'<span class="gl-surum">v{m[1]}</span>' if m else "") + ('<span class="gl-yeni">Yeni</span>' if i == 0 else "")
        kim = re.sub(r"[^a-z0-9]+", "-", (e["tarih"] + "-" + kucuk_ascii(baslik))).strip("-")[:60]
        while kim in gorulen:
            kim += "-2"
        gorulen.add(kim)
        govde.append(
            f'<article class="gl-kayit" id="{kim}"><time datetime="{e["tarih"]}">{tarih_tr(e["tarih"])}</time>'
            f'<div class="gl-kart">{f"<div class=gl-cipler>{cip}</div>" if cip else ""}'
            f'<h3><a href="#{kim}">{html.escape(baslik)}</a></h3><p>{html.escape(e["metin"])}</p></div></article>')
    govde.append("</div></section>")
    ilk = tarih_tr(kayit[-1]["tarih"])
    return f"""<section class="bolum ilk"><div class="sar">
<span class="etiket">Gelişmeler</span><h1>Geliştirme kayıtları. <span class="soluk">Her önemli değişiklik, tarihiyle.</span></h1>
<p class="lede">KairoMesh'e eklenen her önemli değişiklik burada yayımlanır. Ölçülmemiş bir özelliği ölçülmüş gibi yazmayız. Satır satır değişiklik geçmişi <a href="https://github.com/kairodynedynamics/kairo-mesh/commits/main">kaynak deposundadır</a>.</p>
<dl class="gl-ozet"><div><dt>Son sürüm</dt><dd>{sonSurum or "—"}</dd></div><div><dt>Kayıt</dt><dd>{len(kayit)}</dd></div><div><dt>İlk kayıt</dt><dd>{ilk}</dd></div></dl>
<div class="gl-akis">{"".join(govde)}</div></div></section>"""


def kucuk_ascii(s):
    tablo = str.maketrans("çğıöşüÇĞİÖŞÜ", "cgiosuCGIOSU")
    return s.translate(tablo).lower()


AYLAR = ["Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık"]


def tarih_tr(t):
    y, a, g = t.split("-")
    return f"{int(g)} {AYLAR[int(a) - 1]} {y}"


def sar(dosya, baslik, aciklama, govde):
    url = ALAN + "/" + ("" if dosya == "index" else dosya)
    secili = ' aria-current="page"'
    urun = dosya in {d for d, *_ in SAYFALAR + EK_SAYFALAR}
    # üst çubuk her sayfada aynı (Kairodyne Dynamics); yalnız menü değişir: şirket sayfalarında ürüne ve kuruma,
    # KairoMesh sayfalarında KairoMesh'in kendi menüsü
    ogeler = ([("kairomesh", "KairoMesh", "", "")] + SAYFALAR[1:]) if urun else [
        ("kairomesh", "KairoMesh", "", ""), ("kurumlar", "Kurumlar için", "", ""), ("gelismeler", "Gelişmeler", "", ""),
        ("basin", "Basın", "", ""), ("en", "English", "", "")]
    menu = "\n".join(f'<a href="{d}.html"{secili if d == dosya else ""}>{ad}</a>' for d, ad, _, _ in ogeler)
    marka = '<a class="marka-sirket" href="./"><img src="kd-logo.png" alt="" width="29" height="24">Kairodyne Dynamics</a>'
    dil_bag = (f'<link rel="alternate" hreflang="tr" href="{ALAN}/kairomesh">\n<link rel="alternate" hreflang="en" href="{ALAN}/en">'
               if urun else "")
    ld = json.dumps({"@context": "https://schema.org", "@graph": [
        {"@type": "Organization", "@id": ALAN + "/#org", "name": "Kairodyne Dynamics", "alternateName": ["Kairodyne", "Kairo"],
         "url": ALAN + "/", "logo": ALAN + "/icon-512.png",
         "sameAs": ["https://github.com/kairodynedynamics", "https://huggingface.co/kairodynedynamics"]},
        {"@type": "WebSite", "@id": ALAN + "/#site", "url": ALAN + "/", "name": "Kairodyne Dynamics",
         "alternateName": ["Kairodyne", "KairoMesh"], "publisher": {"@id": ALAN + "/#org"}, "inLanguage": "tr"},
        {"@type": "SoftwareApplication", "@id": ALAN + "/#kairo-mesh", "name": "KairoMesh", "alternateName": "Kairo Mesh",
         "url": ALAN + "/kairomesh",
         "applicationCategory": "CommunicationApplication", "operatingSystem": "Android, iOS",
         "description": SAYFALAR[0][3], "creator": {"@id": ALAN + "/#org"}, "inLanguage": "tr",
         "license": "https://github.com/kairodynedynamics/kairo-mesh/blob/main/LICENSE"},
        {"@type": "WebPage", "url": url, "name": baslik, "description": aciklama, "inLanguage": "en" if dosya == "en" else "tr"}]},
        ensure_ascii=False)
    e = html.escape
    dil = "en" if dosya == "en" else "tr"
    return f"""<!doctype html>
<html lang="{dil}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>{e(baslik)}</title>
<meta name="description" content="{e(aciklama)}">
<link rel="canonical" href="{url}">
<meta name="theme-color" content="#0b6e4f">
<meta property="og:type" content="website">
<meta property="og:site_name" content="Kairodyne Dynamics">
<meta property="og:locale" content="{"en_GB" if dosya == "en" else "tr_TR"}">
{dil_bag}
<meta property="og:title" content="{e(baslik)}">
<meta property="og:description" content="{e(aciklama)}">
<meta property="og:url" content="{url}">
<meta property="og:image" content="{ALAN}/og-kairo-mesh.png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta name="twitter:card" content="summary_large_image">
<link rel="icon" type="image/png" href="favicon.png">
<link rel="apple-touch-icon" href="apple-touch-icon.png">
<link rel="stylesheet" href="stil.css">
<script>
// İlk boyamadan önce: hareket katmanı açılacak (görününce açılan öğeler gizli başlar). hareket.js yüklenmezse
// 3 saniye sonra geri alınır; içerik asla gizli kalmaz.
(function(k){{k.classList.add('js');if(matchMedia('(prefers-reduced-motion: reduce)').matches)k.classList.add('az-hareket');
setTimeout(function(){{if(!window.kairoHareket)k.classList.remove('js');}},3000);}})(document.documentElement);
</script>
<script src="hareket.js" defer></script>
<script type="application/ld+json">{ld}</script>
</head>
<body>
<a class="atla" href="#icerik">İçeriğe geç</a>
<header class="ust"><div class="sar">
{marka}
<nav class="ana" aria-label="Ana menü">
{menu}
</nav>
</div></header>
<main id="icerik">
{govde}
</main>
<footer class="alt"><div class="sar">
<div>
<h3>Kairodyne Dynamics</h3>
<p>İnternete ve merkezî altyapıya bağımlı olmayan iletişim yazılımları. KairoMesh: şebeke çöktüğünde de çalışan, yerli geliştirilmiş afet haberleşme sistemi. Araştırma prototipidir; saha tatbikatı ve bağımsız güvenlik denetimi henüz yapılmamıştır.</p>
<p>© {date.today().year} Kairodyne Dynamics. Kaynak kodu <a href="https://github.com/kairodynedynamics/kairo-mesh/blob/main/LICENSE">denetime açıktır</a>; kullanımı Kairodyne Dynamics lisansına bağlıdır.</p>
</div>
<div><h3>KairoMesh</h3><ul>
<li><a href="kairomesh.html">Genel bakış</a></li><li><a href="nasil-calisir.html">Nasıl çalışır</a></li><li><a href="acil-aktarim.html">Acil aktarım</a></li>
<li><a href="dogrulama.html">Doğrulama</a></li><li><a href="simulasyon.html">Simülasyon</a></li></ul></div>
<div><h3>Kurum</h3><ul>
<li><a href="kurumlar.html">Lisans ve pilot</a></li><li><a href="gelismeler.html">Gelişmeler</a></li>
<li><a href="https://github.com/kairodynedynamics/kairo-mesh">Kaynak kod</a></li><li><a href="gizlilik.html">Gizlilik ve KVKK</a></li></ul>
<p class="kucuk">Bu site çerez ve izleme kullanmaz.</p></div>
</div></footer>
</body>
</html>
"""


def triyaj_tablosu():
    """Kural taban çizgisi ve model ölçümü (triyaj/model/kural-*.json, olcum.json) -> HTML tablo."""
    m = URUN / "triyaj" / "model"
    y = lambda x: "%" + f"{100 * x:.1f}".replace(".", ",")  # noqa: E731
    satirlar = []
    for ad, dosya, anahtar in (("Görülmemiş ifadeler", "test", "test"), ("En ağır yazım bozukluğu", "test_agir_gurultu", "agir")):
        k = json.loads((m / f"kural-{dosya}.json").read_text(encoding="utf-8"))
        satirlar.append((f"Kural tabanlı — {ad} ({k['ornek']:,})".replace(",", "."), k, False))
        if (m / "olcum.json").exists():
            o = json.loads((m / "olcum.json").read_text(encoding="utf-8"))[anahtar]
            satirlar.append((f"Telefondaki model — {ad}", o, True))
    alan = [("tur", "Olay türü"), ("aciliyet", "Aciliyet"), ("acil_kacirma", "Hayati çağrıyı kaçırma"), ("kisi", "Kişi sayısı"), ("il", "İl"), ("ilce", "İlçe")]
    return ('<div class="tablo"><table><thead><tr><th>Yöntem ve test kümesi</th>' + "".join(f"<th>{b}</th>" for _, b in alan) + "</tr></thead><tbody>"
            + "".join(("<tr class=\"vurgu\">" if v else "<tr>") + f"<td>{html.escape(a)}</td>" + "".join(f"<td>{y(d[k])}</td>" for k, _ in alan) + "</tr>" for a, d, v in satirlar)
            + "</tbody></table></div>")


def derle():
    if CIKTI.exists():
        shutil.rmtree(CIKTI)
    CIKTI.mkdir()
    for dosya, _, baslik, aciklama in SIRKET + SAYFALAR + EK_SAYFALAR:
        govde = gelismeler_govdesi() if dosya == "gelismeler" else (KOK / "sayfalar" / f"{dosya}.html").read_text(encoding="utf-8")
        if "<!--AFET_TABLO-->" in govde:  # deprem simülasyonu rakamları yalnız sim/rapor.js'ten gelir
            govde = govde.replace("<!--AFET_TABLO-->", subprocess.run(["node", str(URUN / "sim" / "rapor.js"), "html"],
                                  capture_output=True, text=True, encoding="utf-8", check=True).stdout)
        govde = govde.replace("<!--TRIYAJ_TABLO-->", triyaj_tablosu()) if "<!--TRIYAJ_TABLO-->" in govde else govde
        if "<!--AFET_GRAFIK-->" in govde:
            govde = govde.replace("<!--AFET_GRAFIK-->", subprocess.run(["node", str(URUN / "sim" / "rapor.js"), "grafik"],
                                  capture_output=True, text=True, encoding="utf-8", check=True).stdout)
        if "<!--TRIYAJ_SAYI:" in govde:  # <!--TRIYAJ_SAYI:test.tur--> -> %64,8 (olcum.json'dan)
            o = json.loads((URUN / "triyaj" / "model" / "olcum.json").read_text(encoding="utf-8"))
            govde = re.sub(r"<!--TRIYAJ_SAYI:(\w+)\.(\w+)-->",
                           lambda m: "%" + f"{100 * o[m[1]][m[2]]:.1f}".replace(".", ","), govde)
        (CIKTI / f"{dosya}.html").write_text(sar(dosya, baslik, aciklama, govde), encoding="utf-8")
    # basın formunun gönderimden sonra açtığı sayfa: menüde, site haritasında ve arama bildirimlerinde yok
    (CIKTI / "basin-tesekkur.html").write_text(sar("basin-tesekkur", "Teşekkürler — Kairodyne Dynamics", "Basın talebiniz alındı.",
        '<section class="bolum ilk"><div class="sar"><span class="etiket">Basın</span><h1>Teşekkürler. <span class="soluk">Talebiniz alındı.</span></h1>'
        '<p class="lede">En kısa sürede size döneceğiz.</p><div class="dugmeler"><a class="dugme hayalet" href="basin.html">Basın odasına dön</a></div></div></section>'),
        encoding="utf-8")
    (CIKTI / "404.html").write_text(sar("404", "Sayfa bulunamadı — Kairodyne Dynamics", "Aradığınız sayfa bulunamadı.",
        '<section class="bolum ilk"><div class="sar"><h1>Sayfa bulunamadı</h1><p><a href="./">Ana sayfaya dönün</a>.</p></div></section>'),
        encoding="utf-8")
    shutil.copy(KOK / "stil.css", CIKTI / "stil.css")
    shutil.copytree(KOK / "statik", CIKTI, dirs_exist_ok=True)
    (CIKTI / "sim").mkdir(exist_ok=True)
    for f in ("sim.js", "rng.js"):
        shutil.copy(URUN / "src" / f, CIKTI / "sim" / f)
    bugun = date.today().isoformat()
    (CIKTI / "sitemap.xml").write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' +
        "".join(f'  <url><loc>{ALAN}/{"" if d == "index" else d}</loc><lastmod>{bugun}</lastmod></url>\n' for d, *_ in SIRKET + SAYFALAR + EK_SAYFALAR) +
        "</urlset>\n", encoding="utf-8")
    (CIKTI / "robots.txt").write_text(f"User-agent: *\nAllow: /\n\nSitemap: {ALAN}/sitemap.xml\n", encoding="utf-8")
    (CIKTI / "llms.txt").write_text(
        "# KairoMesh — Kairodyne Dynamics\n\n> " + SAYFALAR[0][3] + "\n\n"
        "Durum: araştırma prototipi. Simülasyon ölçümleri ve otomatik testler yayımlandı; gerçek telefonlarla saha tatbikatı ve bağımsız güvenlik denetimi henüz yapılmadı.\n\n"
        "Kaynak kod: https://github.com/kairodynedynamics/kairo-mesh (KairoMesh Kaynak Erişim Lisansı 1.0. Açık kaynak değildir; 2 Aralık 2026'dan beri AGPL-3.0 değildir. Kod yalnız inceleme, denetim ve akademik çalışma için görülebilir; canlı ve ticari kullanım, dağıtım, başka uygulamaya gömme ve barındırma yazılı lisansa bağlı)\n\n## Sayfalar\n\n" +
        "".join(f"- [{ad}]({ALAN}/{'' if d == 'index' else d}): {ack}\n" for d, ad, _, ack in SIRKET + SAYFALAR + EK_SAYFALAR), encoding="utf-8")
    (CIKTI / "netlify.toml").write_text(
        '[build]\n  publish = "."\n\n[build.processing.html]\n  pretty_urls = true\n\n' +
        operator_yonlendirme() + operator_yonlendirme("merkez") +
        "".join(f'[[redirects]]\n  from = "/{e}{u}"\n  to = "/404.html"\n  status = 410\n  force = true\n\n'
                for e in ESKI for u in ("", ".html")) +
        '[[headers]]\n  for = "/*"\n  [headers.values]\n    X-Content-Type-Options = "nosniff"\n    Referrer-Policy = "strict-origin-when-cross-origin"\n'
        '    Content-Security-Policy = "default-src \'self\'; script-src \'self\' \'unsafe-inline\'; style-src \'self\' \'unsafe-inline\'; img-src \'self\' data:; frame-ancestors \'self\' https://huggingface.co"\n\n'
        '[[headers]]\n  for = "/*.txt"\n  [headers.values]\n    Content-Type = "text/plain; charset=utf-8"\n', encoding="utf-8")
    (CIKTI / "README.md").write_text(
        "---\ntitle: Kairodyne Dynamics\nemoji: 📡\ncolorFrom: green\ncolorTo: gray\nsdk: static\npinned: true\nlicense: other\n"
        "short_description: Altyapı çöktüğünde de çalışan teknoloji · KairoMesh\n---\n\n"
        "# Kairodyne Dynamics\n\n" + SIRKET[0][3] + "\n\n## KairoMesh\n\n" + SAYFALAR[0][3] +
        "\n\nResmî site: https://kairodynedynamics.com · KairoMesh: https://kairodynedynamics.com/kairomesh"
        " · Kaynak kod: https://github.com/kairodynedynamics/kairo-mesh\n",
        encoding="utf-8")
    print("derlendi:", len(list(CIKTI.rglob("*"))), "dosya")


def operator_yonlendirme(ad="operator"):
    # /operator: sales demo (test root); /merkez: the central authority every public build sends calls to.
    # <ad>-adres.txt holds the server behind it: a Cloudflare tunnel today, a permanent server later.
    adres_dosyasi = KOK / f"{ad}-adres.txt"
    if not adres_dosyasi.exists():
        return ""
    adres = adres_dosyasi.read_text(encoding="utf-8").strip().rstrip("/")
    assert re.fullmatch(r"https://[a-z0-9.-]+(:[0-9]+)?", adres), adres
    # "/<ad>" itself opens the sign-in page (proxied, never redirected: Netlify ignores the trailing slash when
    # matching, so a /x -> /x/ redirect loops); the server accepts paths with or without the prefix
    return (f'[[redirects]]\n  from = "/{ad}"\n  to = "{adres}/"\n  status = 200\n  force = true\n\n'
            f'[[redirects]]\n  from = "/{ad}/*"\n  to = "{adres}/:splat"\n  status = 200\n  force = true\n\n')


# IndexNow (Bing, Yandex, Seznam; Bing'in dizinini kullanan arama ve yapay zekâ araçları): anahtar dosyası sitede durur.
INDEXNOW = "3ed33dff55babe05b900c6e88d4cec5c"


def indexnow():
    import urllib.request
    adresler = [f"{ALAN}/{'' if d == 'index' else d}" for d, *_ in SIRKET + SAYFALAR + EK_SAYFALAR] + [f"{ALAN}/{e}" for e in ESKI]
    govde = json.dumps({"host": "kairodynedynamics.com", "key": INDEXNOW, "keyLocation": f"{ALAN}/{INDEXNOW}.txt",
                        "urlList": adresler}).encode()
    istek = urllib.request.Request("https://api.indexnow.org/indexnow", data=govde,
                                   headers={"Content-Type": "application/json; charset=utf-8"})
    try:
        with urllib.request.urlopen(istek, timeout=20) as y:
            print("indexnow:", y.status, len(adresler), "adres")
    except Exception as h:  # yayın bundan etkilenmez; Bing birkaç gün içinde yine tarar
        print("indexnow başarısız:", h)


def yayinla():
    """GitHub deposunu ve HF Space'i derlemenin birebir aynası yapar: derlemede olmayan her dosya silinir
    (commit/push ayrı adım). HF Space'in geçmişi tek commit'e indirilir: eski projelerin dosyaları geçmişte de kalmaz."""
    (CIKTI / f"{INDEXNOW}.txt").write_text(INDEXNOW, encoding="utf-8")
    for p in GITHUB_SITE.iterdir():
        if p.name == ".git" or (CIKTI / p.name).exists():
            continue
        shutil.rmtree(p) if p.is_dir() else p.unlink()
        print("silindi:", p.name)
    shutil.copytree(CIKTI, GITHUB_SITE, dirs_exist_ok=True)
    print("yazildi:", GITHUB_SITE)
    # HF: token WSL'deki kairo/.env'de kalır; derleme /mnt/d üzerinden okunur.
    betik = (
        "import sys; sys.path.insert(0, '.'); from _hf_yayinla import _env_token; from huggingface_hub import HfApi; "
        "api = HfApi(token=_env_token()); "
        "r = api.upload_folder(repo_id='kairodynedynamics/KairodyneDynamics', repo_type='space', "
        "folder_path='/mnt/d/Kairodyne-Dynamics/site/cikti', delete_patterns=['*'], "
        "commit_message='Kairodyne Dynamics resmi sitesi'); print('hf:', r); "
        "api.super_squash_history(repo_id='kairodynedynamics/KairodyneDynamics', repo_type='space', "
        "commit_message='Kairodyne Dynamics resmi sitesi'); print('hf gecmis tek commit')")
    # the WSL folder holding _hf_yayinla.py and the token stays on this machine: KAIRO_HF_DIZIN or yerel/hf-dizin.txt
    ayar = URUN / "yerel" / "hf-dizin.txt"
    hf = os.environ.get("KAIRO_HF_DIZIN") or (ayar.read_text(encoding="utf-8").strip() if ayar.exists() else "")
    if not hf:
        return print("hf: KAIRO_HF_DIZIN ya da yerel/hf-dizin.txt yok; HF Space atlandı")
    subprocess.run(["wsl.exe", "-d", "Ubuntu-22.04", "--", "bash", "-c",
                    f"cd {hf} && python3 -c \"{betik}\""], check=True,
                   env={**os.environ, "MSYS_NO_PATHCONV": "1"})


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--yayinla", action="store_true")
    a = ap.parse_args()
    derle()
    if a.yayinla:
        yayinla()
        indexnow()
