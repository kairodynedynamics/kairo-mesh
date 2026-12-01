// KairoMesh sitesi: kaydırmaya bağlı hareket. Bağımlılık yok; kaydırmaya müdahale etmez (yalnız okur).
// "Hareketi azalt" açıksa hiçbir şey hareket etmez: sahneler son hâliyle, sayılar son değeriyle görünür.
(() => {
  const azalt = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const kok = document.documentElement;
  window.kairoHareket = true;
  kok.classList.add('js');
  if (azalt) kok.classList.add('az-hareket');
  const sinirla = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));
  const aralik = (p, a, b) => sinirla((p - a) / (b - a)); // p'nin [a,b] içindeki yeri, 0..1
  const yumusak = (t) => 1 - Math.pow(1 - t, 3);

  // --- 1. Görünce açılan öğeler (başlık satırları, kartlar, sayılar) -------------------------------
  const goster = (el) => {
    el.classList.add('gorundu');
    if (el.dataset.sayi) sayac(el);
  };
  const io = !azalt && 'IntersectionObserver' in window
    ? new IntersectionObserver((es) => es.forEach((e) => { if (e.isIntersecting) { goster(e.target); io.unobserve(e.target); } }),
      { rootMargin: '0px 0px -12% 0px', threshold: 0.15 })
    : null;
  // açılış bölümü hariç: ilk ekrandaki başlık hiç gizlenmez, CSS giriş animasyonuyla gelir
  document.querySelectorAll('main h1, main h2, .kart, .sayi, .adimlar li, .cizelge, .tablo, .zaman li, [data-goster], [data-sayi]')
    .forEach((el) => {
      if (el.closest('.acilis, .yolculuk')) return; // yapışkan sahne kendi hareketini yönetir
      el.classList.add('acilir');
      if (io) io.observe(el); else goster(el);
    });

  // sayılar: 0'dan hedefe (Türkçe biçim: 2.451, %64,8)
  function sayac(el) {
    const hedef = parseFloat(el.dataset.sayi), ondalik = +(el.dataset.ondalik || 0);
    const yaz = (v) => (el.dataset.on || '') + v.toLocaleString('tr-TR', { minimumFractionDigits: ondalik, maximumFractionDigits: ondalik }) + (el.dataset.son || '');
    if (azalt) { el.textContent = yaz(hedef); return; }
    const t0 = performance.now(), sure = 1400;
    const adim = (t) => {
      const k = yumusak(sinirla((t - t0) / sure));
      el.textContent = yaz(hedef * k);
      if (k < 1) requestAnimationFrame(adim);
    };
    requestAnimationFrame(adim);
  }

  // --- 2. Koyu bölümlerde üst çubuk da koyulaşır ---------------------------------------------------
  const ust = document.querySelector('.ust');
  const koyular = document.querySelectorAll('[data-tema="koyu"]');
  if (ust && koyular.length && 'IntersectionObserver' in window) {
    const acik = new Set();
    // üst çubuğun hizasındaki ince bant: koyu bölüm o bantta mı?
    const bant = new IntersectionObserver((es) => {
      es.forEach((e) => (e.isIntersecting ? acik.add(e.target) : acik.delete(e.target)));
      ust.classList.toggle('koyu', acik.size > 0);
    }, { rootMargin: '0px 0px -92% 0px', threshold: 0 });
    koyular.forEach((k) => bant.observe(k));
  }
  addEventListener('scroll', () => ust && ust.classList.toggle('kaydi', scrollY > 8), { passive: true });

  if (azalt) return;

  // --- 3. Sönümlü kaydırma ilerlemesi: [data-sahne] öğelerine --p (0..1) ----------------------------
  // Gerçek kaydırma okunur, gölge değer ona yumuşakça yaklaşır (α≈0,12): hareket ivmeli değil, akıcı.
  const sahneler = [...document.querySelectorAll('[data-sahne]')].map((el) => ({ el, p: 0, hedef: 0, cb: null }));
  const kayit = (el, cb) => { const s = sahneler.find((x) => x.el === el); if (s) s.cb = cb; };
  function hedefHesapla() {
    const h = innerHeight;
    for (const s of sahneler) {
      const r = s.el.getBoundingClientRect();
      // yapışkan sahne: üst kenar ekranın üstüne geldiğinde 0, sahnenin sonu ekranın altına geldiğinde 1
      s.hedef = s.el.dataset.sahne === 'yapiskan'
        ? sinirla(-r.top / Math.max(1, r.height - h))
        : sinirla((h - r.top) / (h + r.height));
    }
  }
  function dongu() {
    hedefHesapla();
    for (const s of sahneler) {
      const once = s.p;
      s.p += (s.hedef - s.p) * 0.12;
      if (Math.abs(s.hedef - s.p) < 0.0005) s.p = s.hedef;
      if (s.p !== once || !s.ilk) {
        s.ilk = true;
        s.el.style.setProperty('--p', s.p.toFixed(4));
        if (s.cb) s.cb(s.p);
      }
    }
    requestAnimationFrame(dongu);
  }

  // --- 4. Açılış: canlı ağ (telefonlar, menzil çizgileri, kuruma atlayan çağrı) -----------------------
  const tuval = document.querySelector('canvas[data-ag]');
  if (tuval) ag(tuval);
  function ag(cv) {
    const ctx = cv.getContext('2d');
    const renk = { cizgi: 'rgba(120,200,170,', dugum: '#7fd8b6', acil: '#ff6b5e', kurum: '#f2c46b', internet: '#4fd1a1' };
    let w = 0, h = 0, dpr = 1, dugumler = [], paket = null, sonPaket = 0, gorunur = true;
    const MENZIL = () => Math.max(110, Math.min(170, w / 9));
    function kur() {
      dpr = Math.min(2, devicePixelRatio || 1);
      w = cv.clientWidth; h = cv.clientHeight;
      cv.width = w * dpr; cv.height = h * dpr;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      const n = Math.round(Math.min(80, Math.max(28, (w * h) / 16000)));
      dugumler = Array.from({ length: n }, () => ({
        x: Math.random() * w, y: Math.random() * h,
        vx: (Math.random() - 0.5) * 0.18, vy: (Math.random() - 0.5) * 0.18, tur: 'tel',
      }));
      // sabit roller: sol altta enkaz altındaki telefon, sağda internete ulaşan telefon, sağ üstte kurum
      dugumler[0] = { x: w * 0.14, y: h * 0.78, vx: 0, vy: 0, tur: 'acil' };
      dugumler[1] = { x: w * 0.82, y: h * 0.42, vx: 0.05, vy: 0.03, tur: 'internet' };
      dugumler[2] = { x: w * 0.9, y: h * 0.14, vx: 0, vy: 0, tur: 'kurum' };
    }
    // o anki menzil grafiğinde enkazdan internetli telefona en kısa yol (BFS)
    function yol() {
      const m = MENZIL(), onceki = new Map([[0, -1]]), kuyruk = [0];
      while (kuyruk.length) {
        const i = kuyruk.shift();
        if (i === 1) break;
        dugumler.forEach((d, j) => {
          if (j === 2 || onceki.has(j)) return;
          if (Math.hypot(d.x - dugumler[i].x, d.y - dugumler[i].y) < m) { onceki.set(j, i); kuyruk.push(j); }
        });
      }
      if (!onceki.has(1)) return null;
      const y = [1];
      while (y[0] !== 0) y.unshift(onceki.get(y[0]));
      return [...y, 2]; // son atlama: internet üzerinden kuruma
    }
    function ciz(t) {
      if (!gorunur) { requestAnimationFrame(ciz); return; }
      ctx.clearRect(0, 0, w, h);
      const m = MENZIL();
      for (const d of dugumler) {
        if (d.tur === 'acil' || d.tur === 'kurum') continue;
        d.x += d.vx; d.y += d.vy;
        if (d.x < 0 || d.x > w) d.vx *= -1;
        if (d.y < 0 || d.y > h) d.vy *= -1;
      }
      // menzil çizgileri
      ctx.lineWidth = 1;
      for (let i = 0; i < dugumler.length; i++) for (let j = i + 1; j < dugumler.length; j++) {
        if (i === 2 || j === 2) continue;
        const a = dugumler[i], b = dugumler[j], u = Math.hypot(a.x - b.x, a.y - b.y);
        if (u < m) {
          ctx.strokeStyle = renk.cizgi + (0.38 * (1 - u / m)).toFixed(3) + ')';
          ctx.beginPath(); ctx.moveTo(a.x, a.y); ctx.lineTo(b.x, b.y); ctx.stroke();
        }
      }
      // çağrı paketi: ~4 saniyede bir yeni yolculuk
      if (!paket && t - sonPaket > 2600) { const y = yol(); if (y) paket = { y, t0: t }; sonPaket = t; }
      if (paket) {
        const atlama = 520, k = (t - paket.t0) / atlama, i = Math.floor(k);
        if (i >= paket.y.length - 1) { paket = null; sonPaket = t; }
        else {
          // geçilen yol yanar
          ctx.strokeStyle = 'rgba(255,107,94,0.55)'; ctx.lineWidth = 2;
          ctx.beginPath();
          for (let s = 0; s <= i; s++) { const d = dugumler[paket.y[s]]; s ? ctx.lineTo(d.x, d.y) : ctx.moveTo(d.x, d.y); }
          const a = dugumler[paket.y[i]], b = dugumler[paket.y[i + 1]], f = yumusak(k - i);
          const x = a.x + (b.x - a.x) * f, y = a.y + (b.y - a.y) * f;
          ctx.lineTo(x, y); ctx.stroke();
          const g = ctx.createRadialGradient(x, y, 0, x, y, 16);
          g.addColorStop(0, 'rgba(255,140,120,0.95)'); g.addColorStop(1, 'rgba(255,107,94,0)');
          ctx.fillStyle = g; ctx.beginPath(); ctx.arc(x, y, 16, 0, 7); ctx.fill();
        }
      }
      // düğümler
      for (const d of dugumler) {
        const r = d.tur === 'tel' ? 2.6 : 5.5;
        ctx.fillStyle = d.tur === 'tel' ? renk.dugum : renk[d.tur];
        ctx.globalAlpha = d.tur === 'tel' ? 0.75 : 1;
        ctx.beginPath(); ctx.arc(d.x, d.y, r, 0, 7); ctx.fill();
        if (d.tur !== 'tel') { // nabız halkası
          const n = (t / 1600 + (d.tur === 'acil' ? 0 : 0.5)) % 1;
          ctx.strokeStyle = ctx.fillStyle; ctx.globalAlpha = 1 - n; ctx.lineWidth = 1.5;
          ctx.beginPath(); ctx.arc(d.x, d.y, 6 + n * 22, 0, 7); ctx.stroke();
        }
      }
      ctx.globalAlpha = 1;
      requestAnimationFrame(ciz);
    }
    kur();
    addEventListener('resize', kur);
    new IntersectionObserver(([e]) => { gorunur = e.isIntersecting; }).observe(cv);
    requestAnimationFrame(ciz);
  }

  // --- 5. Bir çağrının yolculuğu: canlı canvas sahnesi --------------------------------------------
  // Sahne bir zaman çizelgesidir (T: 0..1, bir tur DONGU ms). Görünürken kendiliğinden döner; kullanıcı yapışkan bölümü
  // kaydırırken T kaydırmayı izler, kaydırma durunca döngü kaldığı yerden sürer. Adıma tıklamak o adıma atlar.
  // Ekran dışındayken çizim durur. Mantıksal tuval 640x380; ekran yoğunluğunda (en çok 2x) çizilir.
  const yolculuk = document.querySelector('[data-sahne="yapiskan"].yolculuk');
  const yTuval = yolculuk && yolculuk.querySelector('.y-tuval');
  if (yolculuk && yTuval && yTuval.getContext) {
    const ctx = yTuval.getContext('2d');
    const adimlar = [...yolculuk.querySelectorAll('[data-adim]')];
    const css = getComputedStyle(kok);
    const renk = (ad, yedek) => (css.getPropertyValue(ad).trim() || yedek);
    const R = { acil: renk('--acil', '#ff7a6e'), vurgu: renk('--vurgu', '#4fd1a1'), amber: renk('--amber', '#f2c46b'),
      metin: renk('--metin', '#f1f4f5'), metin2: renk('--metin2', '#b5c0c7'), soluk: renk('--soluk', '#7f8c95'), zemin: '#0b1013' };
    const yaziTipi = (k, a = 600) => `${a} ${k}px Inter, -apple-system, "Segoe UI", system-ui, sans-serif`;
    const W = 640, H = 380, DONGU = 15000;
    const BAS = [0, 0.24, 0.42, 0.68];                    // adımların başladığı T
    const ease = (t) => (t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2);
    const geri = (t) => { const c = 1.7; return 1 + (c + 1) * Math.pow(t - 1, 3) + c * Math.pow(t - 1, 2); }; // hafif taşmalı
    const ara = (t, a, b) => sinirla((t - a) / (b - a));
    const karis = (a, b, k) => a + (b - a) * k;
    const rgba = (hex, a) => { const n = parseInt(hex.replace('#', ''), 16); return `rgba(${n >> 16},${(n >> 8) & 255},${n & 255},${a})`; };

    // düğümler: enkazdaki telefon, üç taşıyıcı, internete ulaşan telefon; kurum binası
    const A = [74, 300], T1 = [196, 196], T2 = [318, 246], T3 = [432, 168], I = [528, 140], K = [590, 46];
    const dugumler = [A, T1, T2, T3, I];
    // Catmull-Rom eğrisi, yay uzunluğuna göre örneklenir: zarf eşit hızla akar
    const egri = (() => {
      const p = [A, ...dugumler, I], ornek = [];
      for (let i = 1; i < p.length - 2; i++) {
        for (let s = 0; s < 40; s++) {
          const t = s / 40, [p0, p1, p2, p3] = [p[i - 1], p[i], p[i + 1], p[i + 2]];
          const f = (k) => 0.5 * (2 * p1[k] + (-p0[k] + p2[k]) * t + (2 * p0[k] - 5 * p1[k] + 4 * p2[k] - p3[k]) * t * t
            + (-p0[k] + 3 * p1[k] - 3 * p2[k] + p3[k]) * t * t * t);
          ornek.push([f(0), f(1)]);
        }
      }
      ornek.push(I);
      const boy = [0];
      for (let i = 1; i < ornek.length; i++) boy.push(boy[i - 1] + Math.hypot(ornek[i][0] - ornek[i - 1][0], ornek[i][1] - ornek[i - 1][1]));
      const top = boy[boy.length - 1];
      const nokta = (u) => {
        const hedef = sinirla(u) * top;
        let lo = 0, hi = boy.length - 1;
        while (hi - lo > 1) { const m = (lo + hi) >> 1; if (boy[m] < hedef) lo = m; else hi = m; }
        const k = (hedef - boy[lo]) / Math.max(1e-6, boy[hi] - boy[lo]);
        return [karis(ornek[lo][0], ornek[hi][0], k), karis(ornek[lo][1], ornek[hi][1], k)];
      };
      // her düğümün eğri üzerindeki konumu (u)
      const duguU = dugumler.map((d) => { let en = 0, ed = 1e9; ornek.forEach((o, i) => { const dd = Math.hypot(o[0] - d[0], o[1] - d[1]); if (dd < ed) { ed = dd; en = i; } }); return boy[en] / top; });
      return { ornek, nokta, duguU };
    })();

    const MESAJ = 'enkazdayız 3 kş bebek var acill';
    const CIPLER = [['tür: enkaz · 1', R.acil], ['kişi: 3', R.vurgu], ['özel: bebek', R.vurgu], ['GPS ±12 m', R.vurgu]];
    const CIP_YER = [[22, 100], [22, 128], [96, 128], [22, 156]]; // balonun altı; telefonlarla çakışmaz
    const yildiz = Array.from({ length: 70 }, (_, i) => [(i * 97.3) % W, (i * 57.7 + 13) % H, ((i * 31) % 7) / 7]);
    let dpr = 1, olcek = 1;
    function boyutla() {
      dpr = Math.min(2, devicePixelRatio || 1);
      const w = yTuval.clientWidth || W;
      olcek = w / W;
      yTuval.width = Math.round(w * dpr); yTuval.height = Math.round(w * (H / W) * dpr);
    }
    boyutla();
    addEventListener('resize', boyutla, { passive: true });

    function yuvarlak(x, y, w, h, r) { ctx.beginPath(); ctx.roundRect ? ctx.roundRect(x, y, w, h, r) : ctx.rect(x, y, w, h); }
    function telefon([x, y], cerceve, parla, ekran) {
      const w = 26, h = 44;
      if (parla > 0) { ctx.save(); ctx.shadowColor = cerceve; ctx.shadowBlur = 22 * parla; }
      yuvarlak(x - w / 2, y - h / 2, w, h, 6); ctx.fillStyle = '#0f171c'; ctx.fill();
      ctx.lineWidth = 2; ctx.strokeStyle = cerceve; ctx.stroke();
      if (parla > 0) ctx.restore();
      yuvarlak(x - w / 2 + 4, y - h / 2 + 6, w - 8, h - 14, 2); ctx.fillStyle = ekran; ctx.fill();
      ctx.fillStyle = rgba('#ffffff', 0.25); ctx.fillRect(x - 4, y + h / 2 - 5, 8, 1.5);
    }
    function dalga([x, y], faz, renk_, guc = 1) {           // telefonun yaydığı radyo dalgası
      for (let k = 0; k < 2; k++) {
        const f = (faz + k * 0.5) % 1;
        ctx.beginPath(); ctx.arc(x, y, 16 + f * 46, 0, Math.PI * 2);
        ctx.strokeStyle = rgba(renk_, (1 - f) * 0.35 * guc); ctx.lineWidth = 1.2; ctx.stroke();
      }
    }
    function zarf(x, y, s, kilitK, a) {
      ctx.save(); ctx.globalAlpha *= a; ctx.translate(x, y); ctx.scale(s, s);
      ctx.shadowColor = R.acil; ctx.shadowBlur = 18;
      yuvarlak(-16, -11, 32, 22, 4); ctx.fillStyle = R.acil; ctx.fill();
      ctx.shadowBlur = 0;
      ctx.beginPath(); ctx.moveTo(-16, -9); ctx.lineTo(0, 3); ctx.lineTo(16, -9);
      ctx.strokeStyle = 'rgba(255,255,255,.9)'; ctx.lineWidth = 1.6; ctx.stroke();
      if (kilitK > 0) {                                       // kilit yukarıdan inip oturur
        const ky = -26 + (1 - geri(kilitK)) * -14;
        ctx.globalAlpha *= sinirla(kilitK * 2);
        yuvarlak(-7, ky, 14, 11, 2); ctx.fillStyle = R.metin; ctx.fill();
        ctx.beginPath(); ctx.arc(0, ky, 4.2, Math.PI, 0); ctx.strokeStyle = R.metin; ctx.lineWidth = 2; ctx.stroke();
      }
      ctx.restore();
    }
    function cip(text, renk_, x, y, a, s = 1) {
      ctx.save(); ctx.globalAlpha *= a; ctx.font = yaziTipi(11.5, 650);
      const w = ctx.measureText(text).width + 22;
      ctx.translate(x, y); ctx.scale(s, s);
      yuvarlak(0, 0, w, 22, 11); ctx.fillStyle = rgba(renk_, 0.14); ctx.fill();
      ctx.strokeStyle = rgba(renk_, 0.45); ctx.lineWidth = 1; ctx.stroke();
      ctx.fillStyle = renk_; ctx.fillText(text, 11, 15);
      ctx.restore();
      return w;
    }

    function ciz(T, saat) {
      ctx.setTransform(dpr * olcek, 0, 0, dpr * olcek, 0, 0);
      ctx.clearRect(0, 0, W, H);
      const son = 1 - ara(T, 0.965, 1);                        // turun sonunda hareketli öğeler söner
      // dar ekranda sahne yarı boyuta iner: yazılı öğeler (balon, haplar, rozet) okunur kalsın diye büyütülür
      const yk = sinirla(0.75 / olcek, 1, 1.45);
      // zemin: ince yıldız noktaları
      for (const [x, y, z] of yildiz) { ctx.fillStyle = rgba('#ffffff', 0.04 + z * 0.06); ctx.fillRect(x, y, 1.2, 1.2); }
      // enkaz
      ctx.fillStyle = 'rgba(255,255,255,.08)';
      ctx.beginPath(); ctx.moveTo(14, 372); ctx.lineTo(36, 330); ctx.lineTo(60, 346); ctx.lineTo(90, 322); ctx.lineTo(128, 348); ctx.lineTo(154, 372); ctx.fill();
      ctx.fillStyle = 'rgba(255,255,255,.05)';
      ctx.beginPath(); ctx.moveTo(98, 372); ctx.lineTo(120, 340); ctx.lineTo(152, 354); ctx.lineTo(182, 372); ctx.fill();

      const tasi = ara(T, 0.42, 0.68), yukle = ara(T, 0.68, 0.76), makbuzK = ara(T, 0.8, 0.92);
      // taşıyıcıların menzili ve sürekli radyo dalgaları
      [T1, T2, T3].forEach((d, i) => {
        ctx.beginPath(); ctx.arc(d[0], d[1], 48, 0, Math.PI * 2); ctx.fillStyle = rgba(R.vurgu, 0.045); ctx.fill();
        dalga(d, saat / 2600 + i * 0.33, R.vurgu, 0.7);
      });
      dalga(A, saat / 1800, R.acil, 0.6 + 0.4 * Math.sin(saat / 300) ** 2);
      // yol: taşınırken çizilir, kalıcı kesik çizgi olarak kalır
      const cizili = Math.max(tasi, 0);
      if (cizili > 0) {
        const n = Math.floor(egri.ornek.length * cizili);
        ctx.save(); ctx.globalAlpha = son;
        ctx.beginPath(); egri.ornek.slice(0, n + 1).forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y)));
        ctx.setLineDash([6, 7]); ctx.lineDashOffset = -saat / 40; ctx.strokeStyle = rgba(R.acil, 0.55); ctx.lineWidth = 2; ctx.stroke();
        ctx.restore();
      }
      // kuruma çıkış hattı
      if (yukle > 0) {
        ctx.save(); ctx.globalAlpha = son;
        ctx.beginPath(); ctx.moveTo(I[0], I[1] - 24); ctx.lineTo(karis(I[0], K[0], ease(yukle)), karis(I[1] - 24, K[1] + 22, ease(yukle)));
        ctx.setLineDash([4, 5]); ctx.lineDashOffset = -saat / 30; ctx.strokeStyle = R.vurgu; ctx.lineWidth = 2; ctx.stroke();
        ctx.restore();
      }
      // telefonlar: zarf yakından geçerken yeşil yanar
      const zarfU = tasi;
      dugumler.forEach((d, i) => {
        if (i === 0) {
          const nabiz = 0.5 + 0.5 * Math.sin(saat / 260);
          return telefon(d, R.acil, 0.4 + 0.5 * nabiz, rgba(R.acil, 0.14 + 0.12 * nabiz));
        }
        const yakin = tasi > 0 && tasi < 1 ? Math.max(0, 1 - Math.abs(zarfU - egri.duguU[i]) * 9) : 0;
        const mak = makbuzK > 0 && makbuzK < 1 ? Math.max(0, 1 - Math.abs((1 - makbuzK) - egri.duguU[i]) * 9) : 0;
        const p = Math.max(yakin, mak);
        const internet = i === 4;
        const cerceve = internet ? R.vurgu : (p > 0.05 ? R.vurgu : R.metin2);
        telefon(d, cerceve, Math.max(p, internet ? 0.35 : 0), rgba(R.vurgu, 0.06 + 0.3 * p));
        if (p > 0.05) {                                          // geçiş anında güçlü dalga
          ctx.beginPath(); ctx.arc(d[0], d[1], 18 + (1 - p) * 40, 0, Math.PI * 2);
          ctx.strokeStyle = rgba(R.vurgu, p * 0.7); ctx.lineWidth = 2; ctx.stroke();
        }
      });
      // internete ulaşan telefonun üstünde Wi-Fi yayları
      for (let k = 0; k < 3; k++) {
        const a = internetA(saat, k, yukle);
        ctx.beginPath(); ctx.arc(I[0], I[1] - 20, 6 + k * 6, Math.PI * 1.2, Math.PI * 1.8);
        ctx.strokeStyle = rgba(R.vurgu, a); ctx.lineWidth = 2; ctx.lineCap = 'round'; ctx.stroke();
      }
      // kurum binası: pencereler sırayla yanar
      const yan = ara(T, 0.75, 0.81) * son;
      ctx.save();
      if (yan > 0) { ctx.shadowColor = R.vurgu; ctx.shadowBlur = 30 * yan; }
      yuvarlak(K[0] - 36, K[1] - 24, 72, 50, 8); ctx.fillStyle = yan > 0 ? rgba(R.vurgu, 0.08 + 0.1 * yan) : '#0f171c'; ctx.fill();
      ctx.strokeStyle = yan > 0.3 ? R.vurgu : rgba(R.metin, 0.7); ctx.lineWidth = 2; ctx.stroke();
      ctx.restore();
      for (let r = 0; r < 2; r++) for (let c = 0; c < 4; c++) {
        const k = ara(yan, (r * 4 + c) / 10, (r * 4 + c) / 10 + 0.25);
        ctx.fillStyle = k > 0 ? rgba(R.vurgu, 0.25 + 0.6 * k) : 'rgba(255,255,255,.08)';
        ctx.fillRect(K[0] - 26 + c * 14, K[1] - 14 + r * 10, 8, 5);
      }
      ctx.font = yaziTipi(12.5, 700); ctx.fillStyle = R.metin; ctx.textAlign = 'center';
      ctx.fillText('Kurum', K[0], K[1] + 18); ctx.textAlign = 'left';

      // 1 · yazılır: mesaj balonu harf harf
      const yaz = ara(T, 0.02, 0.14), balonA = Math.min(ara(T, 0.0, 0.03), 1 - ara(T, 0.26, 0.31));
      if (balonA > 0) {
        ctx.save(); ctx.globalAlpha = balonA;
        const metin = MESAJ.slice(0, Math.round(MESAJ.length * yaz));
        ctx.translate(16, 44); ctx.scale(yk, yk);
        yuvarlak(0, 0, 220, 36, 12); ctx.fillStyle = rgba(R.acil, 0.12); ctx.fill(); ctx.strokeStyle = rgba(R.acil, 0.6); ctx.lineWidth = 1.2; ctx.stroke();
        ctx.beginPath(); ctx.moveTo(24, 36); ctx.lineTo(32, 48); ctx.lineTo(40, 36); ctx.fillStyle = rgba(R.acil, 0.12); ctx.fill();
        ctx.font = `italic ${yaziTipi(13, 500)}`; ctx.fillStyle = R.acil; ctx.fillText(metin, 14, 23);
        if (yaz < 1 && Math.floor(saat / 400) % 2 === 0) {     // yanıp sönen imleç
          const w = ctx.measureText(metin).width; ctx.fillRect(15 + w, 12, 1.5, 15);
        }
        ctx.restore();
      }
      // çıkarılan bilgiler: tek tek belirir, mühürlenirken zarfa akar
      const toplan = ease(ara(T, 0.24, 0.33));
      CIPLER.forEach(([t, r], i) => {
        const gel = ara(T, 0.13 + i * 0.025, 0.17 + i * 0.025);
        if (gel <= 0 || toplan >= 1) return;
        const [x0, y0] = yk > 1.15 ? [22, 44 + 54 * yk + i * 27 * yk] : CIP_YER[i];
        const x = karis(x0, A[0] - 20, toplan), y = karis(y0 + (1 - geri(gel)) * 10, A[1] - 8, toplan);
        cip(t, r, x, y, gel * (1 - toplan * 0.9), yk * (1 - toplan * 0.6));
      });
      // 2 · mühürlenir: zarf belirir, kilit oturur, ışık halkası
      const zarfA = ara(T, 0.3, 0.34) * son * (1 - ara(T, 0.755, 0.77));
      const kilitK = ara(T, 0.34, 0.39);
      const isik = ara(T, 0.385, 0.44);
      if (isik > 0 && isik < 1) {
        ctx.beginPath(); ctx.arc(A[0], A[1], 14 + isik * 60, 0, Math.PI * 2);
        ctx.strokeStyle = rgba(R.metin, (1 - isik) * 0.7); ctx.lineWidth = 2; ctx.stroke();
        ctx.font = yaziTipi(11 * yk, 600); ctx.fillStyle = rgba(R.metin2, Math.sin(isik * Math.PI));
        ctx.fillText('Noise X · yalnız kurum açar', 22, 236);
      }
      // 3 · taşınır: eğri üzerinde iz bırakarak; 4 · kuruma çıkar
      if (zarfA > 0) {
        let x, y, s = 1;
        if (yukle > 0) {
          const k = ease(yukle);
          x = karis(I[0], K[0], k); y = karis(I[1] - 24, K[1] + 4, k); s = 1 - 0.55 * k;
        } else {
          [x, y] = egri.nokta(ease(tasi));
          y -= tasi > 0 && tasi < 1 ? Math.sin(tasi * Math.PI * 4) * 3 : 0;  // hafif süzülme
        }
        if (tasi > 0 && tasi < 1) {                               // iz parçacıkları
          for (let j = 1; j <= 14; j++) {
            const [px, py] = egri.nokta(ease(Math.max(0, tasi - j * 0.012)));
            ctx.beginPath(); ctx.arc(px, py, 3.2 - j * 0.18, 0, Math.PI * 2);
            ctx.fillStyle = rgba(R.acil, (1 - j / 15) * 0.45); ctx.fill();
          }
        }
        zarf(tasi === 0 && yukle === 0 ? A[0] : x, tasi === 0 && yukle === 0 ? A[1] - 34 : y, s, kilitK, zarfA);
      }
      // makbuz: kurumdan aynı yoldan geri döner
      if (makbuzK > 0 && makbuzK < 1) {
        const [x, y] = egri.nokta(1 - ease(makbuzK));
        for (let j = 1; j <= 10; j++) {
          const [px, py] = egri.nokta(1 - ease(Math.max(0, makbuzK - j * 0.012)));
          ctx.beginPath(); ctx.arc(px, py, 3 - j * 0.2, 0, Math.PI * 2); ctx.fillStyle = rgba(R.vurgu, (1 - j / 11) * 0.5); ctx.fill();
        }
        ctx.save(); ctx.shadowColor = R.vurgu; ctx.shadowBlur = 16;
        ctx.beginPath(); ctx.arc(x, y, 11, 0, Math.PI * 2); ctx.fillStyle = R.vurgu; ctx.fill(); ctx.restore();
        ctx.beginPath(); ctx.moveTo(x - 4.5, y); ctx.lineTo(x - 1, y + 3.5); ctx.lineTo(x + 5, y - 3.5);
        ctx.strokeStyle = '#07211a'; ctx.lineWidth = 2.4; ctx.lineCap = 'round'; ctx.lineJoin = 'round'; ctx.stroke();
      }
      // sonuç: "Kurum aldı"
      const tamam = ara(T, 0.91, 0.95) * son;
      if (tamam > 0) {
        ctx.save(); ctx.globalAlpha = tamam;
        const s = geri(tamam) * Math.min(yk, 1.25);
        ctx.translate(A[0] + 26, A[1] - 13); ctx.scale(s, s);
        yuvarlak(0, 0, 132, 26, 13); ctx.fillStyle = R.vurgu; ctx.fill();
        ctx.font = yaziTipi(12.5, 700); ctx.fillStyle = '#07211a'; ctx.fillText('✓ Kurum aldı', 14, 17.5);
        ctx.restore();
      }
    }
    function internetA(saat, k, yukle) {
      const canli = 0.25 + 0.5 * yukle;
      return canli * (0.4 + 0.6 * Math.max(0, Math.sin(saat / 320 - k * 0.9)));
    }

    // zaman çizelgesi: kendiliğinden döngü + kaydırma ile sürme
    let T = 0, onceki = performance.now(), gorunur = false, sonKaydirma = -1e9, kaydirmaP = 0, etkinOnce = -1, calisiyor = false;
    kayit(yolculuk, (p) => {
      if (Math.abs(p - kaydirmaP) > 0.0015 && p > 0.001 && p < 0.999) sonKaydirma = performance.now();
      kaydirmaP = p;
    });
    adimlar.forEach((a, i) => {
      const git = () => { T = BAS[i] + 0.001; sonKaydirma = -1e9; };
      a.addEventListener('click', git);
      a.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); git(); } });
    });
    function kare(simdi) {
      const dt = Math.min(64, simdi - onceki); onceki = simdi;
      if (simdi - sonKaydirma < 1400) T += (kaydirmaP * 0.999 - T) * 0.14;   // kaydırılıyor: kaydırmayı izle
      else T = (T + dt / DONGU) % 1;                                         // durdu: döngü sürer
      ciz(T, simdi);
      const etkin = BAS.filter((b) => T >= b).length - 1;
      if (etkin !== etkinOnce) { adimlar.forEach((a, i) => a.classList.toggle('etkin', i === etkin)); etkinOnce = etkin; }
      const bitis = BAS[etkin + 1] ?? 1;
      adimlar[etkin] && adimlar[etkin].style.setProperty('--ilerleme', ara(T, BAS[etkin], bitis).toFixed(3));
      if (gorunur) requestAnimationFrame(kare); else calisiyor = false;
    }
    const baslat = () => { if (!calisiyor) { calisiyor = true; onceki = performance.now(); requestAnimationFrame(kare); } };
    if ('IntersectionObserver' in window) {
      new IntersectionObserver((es) => { gorunur = es[0].isIntersecting; if (gorunur) baslat(); }, { threshold: 0.05 }).observe(yTuval);
    } else { gorunur = true; baslat(); }
  }

  // --- 6. Çizelge: kaydırdıkça dolan çubuklar ------------------------------------------------------
  document.querySelectorAll('.cizelge').forEach((c) => {
    c.setAttribute('data-sahne', 'gorunum');
    sahneler.push({ el: c, p: 0, hedef: 0, cb: (p) => c.style.setProperty('--dolu', aralik(p, 0.15, 0.5).toFixed(3)) });
  });

  requestAnimationFrame(dongu);
})();
