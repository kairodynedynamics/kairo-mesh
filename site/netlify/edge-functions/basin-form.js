// The press form's gate, before Netlify Forms sees it: a real mail domain, sane lengths, at most 3 posts in 3 minutes per address.
const GECICI = new Set(['mailinator.com', 'guerrillamail.com', '10minutemail.com', 'tempmail.com', 'temp-mail.org', 'yopmail.com',
  'trashmail.com', 'sharklasers.com', 'getnada.com', 'maildrop.cc', 'throwawaymail.com', 'fakeinbox.com', 'dispostable.com', 'mohmal.com']);
const ALANLAR = { 'Talep': 60, 'Ad soyad': 100, 'Kurum veya ekip': 150, 'email': 254, 'Mesaj': 5000 };

/** Does the domain receive mail? Only the domain is asked about, never the address. An unreachable DNS service lets the post through. */
async function postaAlir(alan) {
  try {
    const sor = async (tur) => (await (await fetch(`https://dns.google/resolve?name=${encodeURIComponent(alan)}&type=${tur}`,
      { signal: AbortSignal.timeout(3000) })).json());
    const mx = await sor('MX');
    if (mx.Status === 3) return false; // no such domain
    if (mx.Status !== 0) return true;
    const kayit = (mx.Answer ?? []).filter((k) => k.type === 15);
    if (kayit.length) return kayit.some((k) => !/^\d+\s+\.$/.test(k.data)); // "0 ." (RFC 7505): takes no mail
    return ((await sor('A')).Answer ?? []).some((k) => k.type === 1); // no MX: mail goes to the A record (RFC 5321)
  } catch { return true; }
}

/** null: fine; otherwise what to tell the sender. */
export async function hata(form, alir = postaAlir) {
  if (form.get('form-name') !== 'basin') return 'Form tanınmadı.';
  for (const [ad, enCok] of Object.entries(ALANLAR)) {
    const d = (form.get(ad) ?? '').trim();
    if (!d) return `"${ad === 'email' ? 'E-posta' : ad}" alanı boş bırakılamaz.`;
    if (d.length > enCok) return `"${ad === 'email' ? 'E-posta' : ad}" alanı çok uzun.`;
  }
  const m = /^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@((?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,})$/i.exec(form.get('email').trim());
  if (!m) return 'E-posta adresi geçerli değil.';
  const alan = m[1].toLowerCase();
  if (GECICI.has(alan)) return 'Geçici e-posta adresleri kabul edilmiyor. Size dönebilmemiz için kalıcı bir adres yazın.';
  if (!await alir(alan)) return `"${alan}" adresi e-posta almıyor. Yazımını kontrol edin.`;
  return null;
}

export default async (istek, baglam) => {
  if (istek.method !== 'POST') return; // the thank-you page itself
  const govde = await istek.text();
  const h = govde.length > 40000 ? 'Mesaj çok uzun.' : await hata(new URLSearchParams(govde));
  if (!h) return baglam.next(new Request(istek, { body: govde }));
  const guvenli = h.replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`);
  return new Response(`<!doctype html><html lang="tr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Gönderilemedi — Kairodyne Dynamics</title><link rel="stylesheet" href="/stil.css"></head><body><main><section class="bolum ilk"><div class="sar">
<span class="etiket">Basın</span><h1>Gönderilemedi.</h1><p class="lede">${guvenli}</p>
<div class="dugmeler"><a class="dugme birincil" href="/basin#iletisim" onclick="history.back();return false">Forma dön ve düzelt</a></div></div></section></main></body></html>`,
    { status: 422, headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
};

export const config = { path: '/basin-tesekkur', rateLimit: { windowLimit: 3, windowSize: 180, aggregateBy: ['ip', 'domain'] } };
