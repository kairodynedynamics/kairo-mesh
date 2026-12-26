"""KairoMesh uygulama tanıtım görselleri (mağaza ve site): site/marka/ekran içindeki uygulama görüntülerini (Android
ekranının test ortamındaki çıktısı) telefon çerçevesine koyar.

    python site/marka/uygulama_gorselleri.py   ->  site/statik/uygulama/*.png (1080x1920), *.webp (600) ve medya/uygulama/
"""
import shutil
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

KOK = Path(__file__).resolve().parents[2]
CIKTI = KOK / "site" / "statik" / "uygulama"
MEDYA = KOK / "medya" / "uygulama"
FONT = (KOK / "site" / "statik" / "fonts" / "inter-latin.woff2").as_uri()
FONT2 = (KOK / "site" / "statik" / "fonts" / "inter-latinext.woff2").as_uri()
ISARET = (KOK / "site" / "marka" / "kairomesh-isaret.svg").read_text(encoding="utf-8")

CSS = f"""
@font-face {{ font-family: Inter; font-weight: 400 800; src: url({FONT}) format("woff2"); }}
@font-face {{ font-family: Inter; font-weight: 400 800; src: url({FONT2}) format("woff2");
  unicode-range: U+0100-02BA, U+02BD-02C5, U+02C7-02CC, U+02CE-02D7, U+02DD-02FF; }}
* {{ box-sizing: border-box; }}
body {{ margin: 0; width: 1080px; height: 1920px; overflow: hidden; font-family: Inter, sans-serif;
  background: radial-gradient(ellipse 90% 60% at 50% 0%, #2b3b46, #0d161b 70%); color: #eef4f6; }}
.ust {{ padding: 92px 90px 0; }}
.ust .marka {{ display: flex; align-items: center; gap: 18px; font-weight: 800; font-size: 40px; letter-spacing: -1px; }}
.ust .marka svg {{ width: 64px; height: 64px; }}
.ust .marka b {{ color: #ff6b5e; }}
.ust h1 {{ font-size: 76px; line-height: 1.04; letter-spacing: -2.5px; margin: 40px 0 18px; font-weight: 800; }}
.ust p {{ font-size: 34px; line-height: 1.35; color: #c2d0d7; margin: 0; max-width: 880px; }}
.tel {{ position: absolute; left: 50%; top: 520px; width: 640px; height: 1376px; margin-left: -320px; border-radius: 84px;
  background: #0b1115; padding: 20px; box-shadow: 0 40px 120px -20px rgba(0,0,0,.7), inset 0 0 0 3px #2c3a44; }}
.ekran {{ width: 600px; height: 1336px; border-radius: 66px; overflow: hidden; background: #f2f2f7; padding-top: 38px; }}
.ekran.koyu {{ background: #0e1a22; }}
.ekran img {{ display: block; width: 600px; }}
"""


EKRANLAR = [
    ("1-internetsiz", "İnternet yokken de çalışır.",
     "Baz istasyonu çöktüğünde yardım çağrınız yakındaki telefonlardan geçer; internete ulaşan ilk telefon kuruma iletir."),
    ("2-tek-dokunus", "Tek dokunuşla seçin.",
     "Ne gönderileceği düğmenin hemen üstünde yazar. Yanlışsa aynı düğmeye yine dokunup kaldırırsınız."),
    ("3-bes-saniye", "Yanlış dokunuşa karşı 5 saniye.",
     "Gönder'e basınca büyük bir İptal çıkar. Gönderdikten sonra da çağrınızı geri çekebilirsiniz."),
    ("4-yazin", "İsterseniz yazın.",
     "Adresi, katı, kimlerin olduğunu yazın. Yazdığınız kuruma olduğu gibi gider."),
    ("5-kurum-aldi", "Kurum aldığında bilirsiniz.",
     "Kurumun makbuzu ağdan size geri döner. Sesli sinyal, kurtarıcıların sizi bulmasına yardım eder."),
]


def main():
    CIKTI.mkdir(parents=True, exist_ok=True)
    MEDYA.mkdir(parents=True, exist_ok=True)
    isaret = ISARET.replace('viewBox="0 0 512 512"', 'viewBox="0 0 512 512" width="64" height="64"')
    with sync_playwright() as p:
        t = p.chromium.launch()
        s = t.new_page(viewport={"width": 1080, "height": 1920})
        for ad, baslik, alt in EKRANLAR:
            sinif = " koyu" if ad.startswith("3") else ""
            resim = (KOK / "site" / "marka" / "ekran" / f"{ad}.png").as_uri()
            html = (f'<!doctype html><html><head><meta charset="utf-8"><style>{CSS}</style></head><body>'
                    f'<div class="ust"><div class="marka">{isaret}<span>Kairo<b>Mesh</b></span></div><h1>{baslik}</h1><p>{alt}</p></div>'
                    f'<div class="tel"><div class="ekran{sinif}"><img src="{resim}"></div></div></body></html>')
            gecici = CIKTI / f"_{ad}.html"
            gecici.write_text(html, encoding="utf-8")
            s.goto(gecici.as_uri())
            s.evaluate("document.fonts.ready")
            s.wait_for_timeout(200)
            hedef = CIKTI / f"{ad}.png"
            s.screenshot(path=str(hedef))
            gecici.unlink()
            shutil.copy(hedef, MEDYA / f"{ad}.png")
            Image.open(hedef).convert("RGB").resize((600, 1067), Image.LANCZOS).save(hedef.with_suffix(".webp"), quality=86)
        t.close()
    print("uygulama görselleri:", CIKTI)


if __name__ == "__main__":
    main()
