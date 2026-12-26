// The authority side: opens emergency envelopes sealed to its key, answers with their receipts, keeps the reports,
// and signs announcements that phones carry to the public. Runs on the authority's (or a pilot partner's) server,
// never on a phone; a phone with internet only forwards bytes.
//
// What the authority learns per report: the sender's long-term public key, the sealed send time, and the report
// itself (triage fields, GPS location, free text). Couriers and gateways learn none of it.
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import { open, seal, sha256, recipientTag, hasWork, workDay, DAY_MS, verifySignature } from './crypto.js';
import { gunluk } from './gunluk.js';

const SKEW_MS = 3600000, MAX_REPORT = 64 * 1024, NOTICE_TEXT = 600;
// One batched upload: at most TOPLU_ADET envelopes and TOPLU_BAYT bytes (a gateway kit on a satellite link sends what
// it collected in a few requests instead of one round trip per call).
export const TOPLU_ADET = 500, TOPLU_BAYT = 8 * 1024 * 1024;

// --- Toplu yükleme (POST /v1/acil/toplu) ------------------------------------------------------------------------
// Request: repeated [u32 length][envelope]. Response: one 17-byte record per envelope, in order:
// [status][receipt 16] with status 1 = received (the receipt follows), 2 = refused for good (drop it, as 422),
// 0 = not processed (retry later; the receipt bytes are zero).
export function topluKodla(zarflar) {
  return Buffer.concat(zarflar.flatMap((z) => { const n = Buffer.alloc(4); n.writeUInt32BE(z.length); return [n, Buffer.from(z)]; }));
}
export function topluCoz(govde) {
  const out = [];
  for (let i = 0; i < govde.length;) {
    if (govde.length - i < 4) throw new RangeError('eksik uzunluk');
    const n = govde.readUInt32BE(i); i += 4;
    if (n < 1 || n > MAX_REPORT || govde.length - i < n) throw new RangeError('bozuk zarf uzunluğu');
    out.push(govde.subarray(i, i + n)); i += n;
    if (out.length > TOPLU_ADET) throw new RangeError('çok fazla zarf');
  }
  return out;
}
// [receipt | BEKLE (kept, no receipt yet: retry later) | null (refused)] -> body
export const BEKLE = 'bekle';
export function topluYanit(sonuclar) {
  return Buffer.concat(sonuclar.map((r) => (Buffer.isBuffer(r) ? Buffer.concat([Buffer.from([1]), r])
    : Buffer.concat([Buffer.from([r === BEKLE ? 0 : 2]), Buffer.alloc(16)]))));
}
export function topluYanitCoz(govde, adet) { // -> [receipt | Buffer(0) refused | null retry]
  if (govde.length !== adet * 17) throw new RangeError('yanıt boyu tutmuyor');
  return Array.from({ length: adet }, (_, i) => {
    const d = govde[i * 17], r = govde.subarray(i * 17 + 1, i * 17 + 17);
    return d === 1 ? Buffer.from(r) : d === 2 ? Buffer.alloc(0) : null;
  });
}

// --- Kit kodu ------------------------------------------------------------------------------------------------------
// Turns an authority's phone into a field kit: bigger store for others' calls, carrying even
// on battery, and uploads to a local Çağrı İşlem Merkezi server on the site's own network. Signed with the authority's
// announcement key, which every phone already trusts: a stranger cannot make phones send calls to his laptop.
// Each code is issued to one person or device, has its own id and an end date, and can be withdrawn on its own
// ("#kitiptal1" notices, kitIptalMetinleri): a leaked code stops working without touching any other kit.
//   KAIROKIT2;<kit id, 12 hex>;<kit adı>;<yerel ÇİM adresi or empty>;<ÇİM kimliği>;<bitiş, ms>;<imza, base64>
//   (signed: "kairo-kit-2\n" + the first six fields)
export const KIT_ONEK = 'kairo-kit-2\n';
const KIT_ID = /^[0-9a-f]{12}$/, CIM_ID = /^[a-z0-9-]{2,30}$/;
export function kitKoduImzala({ id, ad, adres = '', cim, bitis }, signer) {
  if (!KIT_ID.test(id ?? '')) throw new Error('kit kimliği 12 onaltılık karakter olmalı');
  if (!ad || /[;\n]/.test(ad) || ad.length > 80) throw new Error('kit adı 1-80 karakter, ";" içermeden');
  if (adres && !/^https?:\/\/[^;\s]+$/.test(adres)) throw new Error('yerel adres http(s):// ile başlamalı');
  if (!CIM_ID.test(cim ?? '')) throw new Error('ÇİM kimliği geçersiz');
  if (!Number.isSafeInteger(bitis) || bitis <= 0) throw new Error('bitiş zamanı geçersiz');
  const govde = ['KAIROKIT2', id, ad, adres.replace(/\/$/, ''), cim, String(bitis)].join(';');
  return `${govde};${b64(signer.sign(Buffer.from(KIT_ONEK + govde)))}`;
}
// { id, ad, adres, cim, bitis }, or null when malformed, not signed by `signPub`, or past its end date.
export function kitKoduAc(kod, signPub, simdi = Date.now()) {
  const p = String(kod).trim().split(';');
  if (p.length !== 7 || p[0] !== 'KAIROKIT2' || !KIT_ID.test(p[1]) || !p[2] || !CIM_ID.test(p[4]) || !/^\d{1,15}$/.test(p[5])) return null;
  if (p[3] && !/^https?:\/\//.test(p[3])) return null;
  const msg = Buffer.from(KIT_ONEK + p.slice(0, 6).join(';'));
  if (!verifySignature(signPub, msg, Buffer.from(p[6], 'base64'))) return null;
  const bitis = Number(p[5]);
  return bitis > simdi ? { id: p[1], ad: p[2], adres: p[3], cim: p[4], bitis } : null;
}

// --- Makine duyuruları ---------------------------------------------------------------------------------------------
// Signed like any announcement and carried by the mesh, but read by the app, not shown (src/node.js keeps them in
// their own table). "#cim1": a Çağrı İşlem Merkezi's own sealing key and area, so phones in that area also seal
// their calls to it and the ÇİM reads them without internet; "-" withdraws it. "#kitiptal1": withdrawn kit codes.
export const cimDuyuruMetni = ({ id, enlem, boylam, yaricapKm, pub, ad }) =>
  `#cim1;${id};${enlem};${boylam};${yaricapKm};${b64(pub)};${String(ad).replace(/[;\n]/g, ' ')}`;
export const cimKaldirMetni = (id) => `#cim1;${id};-`;
// withdraws an announcement on every phone (id: the 8 bytes after the type byte of its frame, hex)
export const duyuruKimligi = (frame) => Buffer.from(frame).subarray(1, 9).toString('hex');
export const duyuruGeriMetni = (id) => `#geri1;${id}`;
export function kitIptalMetinleri(idler) {
  const out = [];
  let parca = [];
  for (const id of idler) {
    if (!KIT_ID.test(id)) continue;
    if (Buffer.byteLength(`#kitiptal1;${[...parca, id].join(',')}`) > NOTICE_TEXT) { out.push(`#kitiptal1;${parca.join(',')}`); parca = []; }
    parca.push(id);
  }
  if (parca.length) out.push(`#kitiptal1;${parca.join(',')}`);
  return out;
}

// --- Geri kanal (POST /v1/cevap) ------------------------------------------------------------------------------------
// The authority's (or a ÇİM's) answer to a caller: ordinary sealed mail to the caller's key, "#cevap1;<1: ring>;<ref>;<durum>;
// <metin>" (src/node.js `oku`). Phones with internet ask for the answers to calls they made or carried by the calls'
// mesh ids and bring them into the mesh; a field kit gets them from its ÇİM. The answer's receipt, which only the
// caller's phone can produce, comes back the same way: the authority then knows the phone was alive and has read it.
export const zarfKimligi = (env, makbuzOzeti) => sha256(env, makbuzOzeti).subarray(0, 8).toString('hex');
export const makbuzOzeti = (makbuz) => sha256(makbuz).subarray(0, 16);
// `cagriMakbuzu`: the receipt of the call it answers; its hash's start is the <ref>, so a caller with two calls sees which.
export function cevapYap(identity, aliciPub, { ses = false, durum = '', metin = '', cagriMakbuzu = null }, simdi = Date.now()) {
  const makbuz = randomBytes(16), t = Buffer.alloc(8), rh = makbuzOzeti(makbuz);
  t.writeBigUInt64BE(BigInt(simdi));
  const env = seal(identity, aliciPub, Buffer.concat([makbuz, t, Buffer.from(`#cevap1;${ses ? 1 : 0};${cagriMakbuzu ? makbuzOzeti(cagriMakbuzu).toString('hex').slice(0, 16) : ''};${String(durum).replace(/;/g, ' ')};${metin}`)]));
  return { id: zarfKimligi(env, rh), env, rh };
}
export const cevapPaketi = ({ env, rh }, aliciPub, simdi = Date.now()) => Buffer.concat([recipientTag(aliciPub, simdi), rh, env]);
export const CEVAP_KAYIT = 24, CEVAP_ADET = 256;
export function cevapSorguCoz(b) { // -> [{ id, makbuz | null }]
  if (!b.length || b.length % CEVAP_KAYIT || b.length > CEVAP_KAYIT * CEVAP_ADET) throw new RangeError('bozuk sorgu');
  return Array.from({ length: b.length / CEVAP_KAYIT }, (_, i) => {
    const r = b.subarray(i * CEVAP_KAYIT, (i + 1) * CEVAP_KAYIT), m = r.subarray(8);
    return { id: r.subarray(0, 8).toString('hex'), makbuz: m.some((x) => x) ? Buffer.from(m) : null };
  });
}

// --- Kurum kodu ve kök onayı ----------------------------------------------------------------------------------
// Bir telefon çağrılarını hangi kuruma gönderdiğini "kurum kodu"ndan öğrenir. Kod yalnız kurumun kendi anahtarları
// olsaydı, sahte bir kod yayan biri ("AFAD'ın yeni kodu") o telefonların çağrılarını ve konumlarını kendine
// yönlendirebilir, sahte imzalı duyuru gönderebilirdi. Bu yüzden kod, uygulamaya gömülü bir kök anahtarla
// (yetkili makamın, ör. AFAD) imzalanır; telefon onaysız kodu kabul etmez.
//   <mühür, base64> ; <duyuru imzası, base64> ; <https sunucu> ; <kurum adı> ; <kök imzası, base64>
// Kök, ilk dört alanı "kairo-kurum-1\n" önekiyle imzalar.
export const KURUM_ONEK = 'kairo-kurum-1\n';
const b64 = (b) => Buffer.from(b).toString('base64');

export function kurumKoduOnayla({ muhur, imza, adres, ad }, kok) {
  if (!/^https?:\/\//.test(adres)) throw new Error('sunucu adresi http(s):// ile başlamalı');
  if (!ad || /[;\n]/.test(ad) || ad.length > 80) throw new Error('kurum adı 1-80 karakter, ";" içermeden');
  const govde = [b64(muhur), b64(imza), adres.replace(/\/$/, ''), ad].join(';');
  return `${govde};${b64(kok.sign(Buffer.from(KURUM_ONEK + govde)))}`;
}

// Geçerliyse { muhur, imza, adres, ad, kok } döner; kökü `kokler` içinde olmayan ya da bozuk kod için null.
export function kurumKoduAc(kod, kokler) {
  const p = String(kod).trim().split(';');
  if (p.length !== 5 || !/^https?:\/\//.test(p[2]) || !p[3]) return null;
  const muhur = Buffer.from(p[0], 'base64'), imza = Buffer.from(p[1], 'base64'), sig = Buffer.from(p[4], 'base64');
  if (muhur.length !== 32 || imza.length !== 32) return null;
  const msg = Buffer.from(KURUM_ONEK + p.slice(0, 4).join(';'));
  const kok = kokler.find((k) => verifySignature(k, msg, sig));
  return kok ? { muhur, imza, adres: p[2], ad: p[3], kok } : null;
}

// A report comes from an unknown phone: only known fields of the right type and size are kept. Without this one
// envelope with `"ozel": "x"` crashed the dashboard (and, saved in the log, again after every restart), and
// `"aciliyet": -1` put a fake report above every real call. An urgency out of range counts as 2: below
// "life-threatening", above everything routine. The apps send none (every call is urgent): it follows from the type.
const METIN = (v, n) => (typeof v === 'string' ? v.slice(0, n) : undefined);
const SAYI = (v, a, b) => (Number.isFinite(v) && v >= a && v <= b ? v : undefined);
const ALT = (x, f) => (typeof x === 'object' && x !== null && !Array.isArray(x) ? f(x) : undefined);
const LISTE = (x) => (Array.isArray(x) ? x.filter((o) => typeof o === 'string').slice(0, 12).map((o) => o.slice(0, 32)) : undefined);

export function raporTemizle(r) {
  if (typeof r !== 'object' || r === null || Array.isArray(r)) return null;
  const k = typeof r.konum === 'object' && r.konum !== null ? r.konum : {};
  const enlem = SAYI(k.enlem, -90, 90), boylam = SAYI(k.boylam, -180, 180);
  const t = {
    v: SAYI(r.v, 0, 99), tur: METIN(r.tur, 32),
    aciliyet: r.aciliyet === undefined ? kuralAciliyet(r.tur, LISTE(r.ozel)) : Number.isInteger(r.aciliyet) && r.aciliyet >= 1 && r.aciliyet <= 4 ? r.aciliyet : 2,
    kisi: Number.isInteger(r.kisi) ? SAYI(r.kisi, 0, 10000) : undefined,
    ozel: Array.isArray(r.ozel) ? r.ozel.filter((o) => typeof o === 'string').slice(0, 12).map((o) => o.slice(0, 32)) : undefined,
    metin: METIN(r.metin, 1000), kaynak: METIN(r.kaynak, 32), iptal_ref: METIN(r.iptal_ref, 64),
    il: METIN(r.il, 80), ilce: METIN(r.ilce, 80), mahalle: METIN(r.mahalle, 120), sokak: METIN(r.sokak, 120), bina: METIN(r.bina, 120),
    konum: enlem !== undefined && boylam !== undefined
      ? { enlem, boylam, dogruluk_m: SAYI(k.dogruluk_m, 0, 1e6), zaman: SAYI(k.zaman, 0, 1e14), kaynak: METIN(k.kaynak, 16) } : undefined,
    zaman: SAYI(r.zaman, 0, 1e14),
    // the sending phone: model, system, app version, battery (a rescuer needs to know a phone may die soon)
    cihaz: ALT(r.cihaz, (c) => ({ model: METIN(c.model, 64), sistem: METIN(c.sistem, 32), uygulama: METIN(c.uygulama, 16),
      pil: SAYI(c.pil, 0, 100), sarj: typeof c.sarj === 'boolean' ? c.sarj : undefined })),
    // what the caller tapped, and what the phone's model read from the text (shown side by side to the dispatcher)
    secim: ALT(r.secim, (s) => ({ tur: METIN(s.tur, 32), kisi: Number.isInteger(s.kisi) ? SAYI(s.kisi, 0, 10000) : undefined, ozel: LISTE(s.ozel) })),
    okuma: ALT(r.okuma, (o) => ({
      model: METIN(o.model, 16), ms: SAYI(o.ms, 0, 600000), tur: METIN(o.tur, 32),
      aciliyet: Number.isInteger(o.aciliyet) && o.aciliyet >= 1 && o.aciliyet <= 4 ? o.aciliyet : undefined,
      kisi: Number.isInteger(o.kisi) ? SAYI(o.kisi, 0, 10000) : undefined, ozel: LISTE(o.ozel),
      il: METIN(o.il, 80), ilce: METIN(o.ilce, 80), mahalle: METIN(o.mahalle, 120), sokak: METIN(o.sokak, 120), bina: METIN(o.bina, 120),
    })),
  };
  return JSON.parse(JSON.stringify(t)); // drops undefined fields
}

// `identity`: the sealing key (X25519). `signer`: the announcement key (Ed25519). `log`: a JSON-lines file the
// reports are appended to and reloaded from on restart (a real deployment backs it with its own database).
// `saklamaMs`: reports older than this (by arrival) are deleted, from memory and from the log (KVKK: kept no longer
// than needed); null keeps everything.
// `ekKimlikler`: further sealing keys to try (the Merkez holds every ÇİM's key: phones in a ÇİM's area seal their
// calls to it as well). A call is keyed by its sender and receipt (cagriAnahtari), so its two copies, and the same
// envelope forwarded by many gateways, count once, and the Merkez and a ÇİM name it alike.
export const cagriAnahtari = (senderPub, receipt) => sha256('kairo-cagri-1', senderPub, receipt).toString('hex');
export function createAuthority({ identity, signer = null, now = Date.now, onReport = () => {}, log = null, saklamaMs = null, ekKimlikler = () => [] }) {
  const reports = new Map(); // call key -> entry (keys written before cagriAnahtari are envelope hashes)
  const cagriIndeks = new Map(); // "<sender hex>:<receipt hex>" -> call key
  const zarfCagri = new Map(); // envelope hash -> call key, for envelopes opened since start
  const indeksle = (e) => cagriIndeks.set(`${e.sender}:${e.receipt.toString('hex')}`, e.key);
  const notices = [];
  let surum = 0, onbellek = null, sonTemizlik = -Infinity; // `reports` sorted with warning signs, until a new report
  // Envelope hashes of reports deleted for retention: the hash alone, no personal data. Any phone that carried a
  // call (and keeps what it carries on disk) could upload it again after the deletion; it must not come back as a
  // fresh call. Such an envelope is refused for good (422), so the courier drops it.
  const silinenler = new Set();
  const defter = log ? gunluk(log) : null;
  if (defter)
    for (const e of defter.kayitlar.splice(0)) {
      if (e.silindi && typeof e.key === 'string') { silinenler.add(e.key); continue; }
      const report = raporTemizle(e.report); // logs written before field checks existed are cleaned on load
      if (report && typeof e.key === 'string') {
        const entry = { ...e, report, receipt: Buffer.from(String(e.receipt), 'hex') };
        reports.set(e.key, entry);
        indeksle(entry);
      }
    }

  const yazilir = (e) => ({ ...e, receipt: e.receipt.toString('hex') });
  // Deletes what is past the retention period, and rewrites the log without it (a temp file and a rename, so a
  // crash leaves the old log whole). At most once an hour.
  function temizle() {
    if (saklamaMs == null || now() - sonTemizlik < SAAT) return;
    sonTemizlik = now();
    let silinen = 0;
    for (const [k, e] of reports) if (now() - e.receivedAt > saklamaMs) {
      reports.delete(k); silinenler.add(k); cagriIndeks.delete(`${e.sender}:${e.receipt.toString('hex')}`); silinen++;
    }
    if (silinen) zarfCagri.clear();
    if (!silinen) return;
    surum++;
    defter?.yenidenYaz([...[...silinenler].map((key) => ({ key, silindi: true })), ...[...reports.values()].map(yazilir)]);
  }
  temizle();
  // a quiet server deletes on time too, not only when a call or a dashboard read comes in
  if (saklamaMs != null) setInterval(temizle, SAAT).unref();

  // { receipt, key } for a call (new or known); { acilamadi: true } for a well-formed envelope sealed to a key this
  // server does not hold (a ÇİM keeps those for the Merkez); { red: true } for one that lacks its proof of work, was
  // deleted for retention, or is malformed.
  function al(envelope) {
    const zk = sha256(envelope).toString('hex');
    const bilinen = reports.get(zarfCagri.get(zk) ?? zk);
    if (bilinen) return { receipt: bilinen.receipt, key: bilinen.key };
    if (silinenler.has(zk) || !hasWork(envelope)) return { red: true };
    let msg = null;
    for (const k of [identity, ...ekKimlikler()]) { try { msg = open(k, envelope.subarray(0, -8)); break; } catch { /* next key */ } }
    if (!msg) return { acilamadi: true };
    if (msg.body.length < 24) return { red: true };
    const receipt = Buffer.from(msg.body.subarray(0, 16)), sender = msg.senderPub.toString('hex');
    const key = cagriIndeks.get(`${sender}:${receipt.toString('hex')}`) ?? cagriAnahtari(msg.senderPub, receipt);
    if (silinenler.has(key)) return { red: true };
    const hatirla = () => { if (zarfCagri.size > 200000) zarfCagri.clear(); zarfCagri.set(zk, key); };
    const known = reports.get(key);
    if (known) { hatirla(); return { receipt: known.receipt, key }; }
    const sentAt = Number(msg.body.readBigUInt64BE(16));
    let report;
    try { report = raporTemizle(JSON.parse(msg.body.subarray(24).toString('utf8'))); } catch { return { red: true }; }
    if (!report) return { red: true };
    // A send time outside the mesh's lifetime is no reason to refuse: a phone whose clock was reset (a drained
    // battery, no network to set it) sends real calls too. It is a warning sign instead (saat-supheli): the time
    // cannot be trusted, and an envelope made long before (a stockpile of junk) looks the same.
    const saatSupheli = now() - sentAt > DAY_MS + SKEW_MS || sentAt - now() > SKEW_MS;
    // the proof of work names the day it was made for: one made for another day than the call was sealed on was
    // prepared in advance (src/crypto.js addWork); 0 is an app from before 0.8.0, which named none
    const isGun = workDay(envelope), hazir = isGun !== 0 && Math.abs(isGun - Math.floor(sentAt / DAY_MS)) > 1;
    const entry = { key, receipt, report, sender, sentAt, receivedAt: now(), ...(saatSupheli ? { saatSupheli } : {}), ...(hazir ? { hazir } : {}) };
    kaydet(entry);
    hatirla();
    return { receipt, key };
  }
  function kaydet(entry) {
    temizle();
    // on file first: if the disk is full this throws, the call is not remembered either, and the phone (no receipt)
    // keeps it and tries again
    defter?.ekle(yazilir(entry));
    reports.set(entry.key, entry);
    indeksle(entry);
    surum++;
    onReport(entry);
  }
  // Wait for this before a receipt leaves the server: resolves once every call taken so far is on the disk.
  const kalici = () => defter?.kalici() ?? Promise.resolve();
  // Returns the 16-byte receipt, or null (see al).
  const receive = (envelope) => al(envelope).receipt ?? null;

  // A call another server already opened (a ÇİM receives its area's calls from the Merkez this way). The fields are
  // checked like an envelope's; a call already here, under either copy, is not added twice.
  function disaridan(e) {
    if (typeof e !== 'object' || e === null || !/^[0-9a-f]{64}$/.test(e.key) || !/^[0-9a-f]{32}$/.test(e.receipt) || !/^[0-9a-f]{64}$/.test(e.sender)) return false;
    if (reports.has(e.key) || silinenler.has(e.key) || cagriIndeks.has(`${e.sender}:${e.receipt}`)) return false;
    const report = raporTemizle(e.report);
    if (!report) return false;
    kaydet({ key: e.key, receipt: Buffer.from(e.receipt, 'hex'), report, sender: e.sender, sentAt: Number(e.sentAt) || 0,
      receivedAt: Number(e.receivedAt) || now(), ...(e.saatSupheli === true ? { saatSupheli: true } : {}), ...(e.hazir === true ? { hazir: true } : {}) });
    return true;
  }
  const disaVer = (key) => { const e = reports.get(key); return e ? yazilir(e) : null; };

  // A signed announcement frame for the mesh: [5][id 8][issued 8][expires 8][len 2][text][sig 64].
  function announce(text, validMs = 12 * 3600000) {
    if (!signer) throw new Error('no signing key configured');
    const body = Buffer.from(text, 'utf8');
    if (body.length > NOTICE_TEXT) throw new RangeError(`announcement over ${NOTICE_TEXT} bytes`);
    const head = Buffer.alloc(27);
    head[0] = 5;
    randomBytes(8).copy(head, 1);
    head.writeBigUInt64BE(BigInt(now()), 9);
    head.writeBigUInt64BE(BigInt(now() + validMs), 17);
    head.writeUInt16BE(body.length, 25);
    const unsigned = Buffer.concat([head, body]);
    const frame = Buffer.concat([unsigned, signer.sign(unsigned)]);
    for (let i = notices.length; i--;) if (notices[i].expires <= now()) notices.splice(i, 1);
    notices.push({ frame, expires: now() + validMs, text });
    return frame;
  }

  // Most urgent first, then oldest first: the order a dispatcher works through. Each entry carries its warning
  // signs (sinyaller); a call its own sender withdrew sinks below the rest of its urgency level.
  const asagi = (e) => e.sinyaller.some((s) => ['iptal-edildi', 'metin-ilgisiz', 'test-cihazi'].includes(s.kod));
  // a call with a doubtful clock is placed by when it arrived
  const zaman = (e) => (e.saatSupheli ? e.receivedAt : e.sentAt);
  const sorted = () => {
    temizle();
    if (onbellek?.surum === surum) return onbellek.liste;
    const tum = [...reports.values()], dizin = dizinle(tum);
    const liste = tum.map((e) => ({ ...e, sinyaller: sinyaller(e, tum, dizin) })).sort((a, b) =>
      ((a.report.aciliyet ?? 4) - (b.report.aciliyet ?? 4))
      || (asagi(a) - asagi(b))
      || (zaman(a) - zaman(b)));
    onbellek = { surum, liste };
    return liste;
  };

  return {
    pub: identity.pub, signPub: signer?.pub ?? null, receive, al, kalici, disaridan, disaVer, announce, kapat: () => defter?.kapat(),
    get surum() { return surum; },
    cagriOf: (zarfHash) => zarfCagri.get(zarfHash) ?? (reports.has(zarfHash) ? zarfHash : null),
    get reports() { return sorted(); },
    get notices() { return notices.filter((n) => n.expires > now()); },
  };
}

// --- Warning signs on a report (docs/09-sahte-ihbar.md) ---------------------------------------------------------
// Nothing can prove a call is true: the authority only learns what the sender wrote. These signs put the calls
// that look forged or abusive in front of the dispatcher; none of them deletes or hides a call.
const TEMEL = { enkaz: 1, yangin: 1, saglik: 2, yardim: 2, kayip: 2, barinma: 3, gida_su: 3, guvende: 4, iptal: 4, konum: 4 };
const EK = ['iptal', 'konum']; // follow-ups to a call (a correction, a fresher location), not calls themselves
export function kuralAciliyet(tur, ozel = []) {
  const a = TEMEL[tur] ?? 4;
  return a > 1 && !['guvende', ...EK].includes(tur) && ozel.some((o) => ['bebek', 'yarali', 'hamile'].includes(o)) ? a - 1 : a;
}
const SAAT = 3600000;
// Reports grouped by sender and by text: the warning signs compare a report with the same sender's or the same
// text's, and scanning every report for each one made a busy dashboard slow (10,000 reports: 10^8 comparisons).
const metinAnahtari = (r) => (r.metin ?? '').trim().toLocaleLowerCase('tr');
export function dizinle(tum) {
  const gonderen = new Map(), metin = new Map();
  for (const e of tum) {
    if (!gonderen.has(e.sender)) gonderen.set(e.sender, []);
    gonderen.get(e.sender).push(e);
    const m = metinAnahtari(e.report);
    if (m.length >= 10) { if (!metin.has(m)) metin.set(m, []); metin.get(m).push(e); }
  }
  return { gonderen, metin };
}
// the freshest location the sender sent after this call (and before their next call): phones keep looking for a
// GPS fix after sending and send it as a follow-up. `tum` may be all reports or only this sender's.
export function sonKonum(e, tum) {
  const sonraki = tum.filter((o) => o.sender === e.sender && !EK.includes(o.report.tur) && o.sentAt > e.sentAt)
    .reduce((m, o) => Math.min(m, o.sentAt), Infinity);
  return tum.filter((o) => o.sender === e.sender && o.report.tur === 'konum' && o.report.konum && o.sentAt > e.sentAt && o.sentAt < sonraki)
    .reduce((m, o) => (!m || o.sentAt > m.sentAt ? o : m), null);
}
export function sinyaller(e, butun, dizin = dizinle(butun)) {
  const tum = dizin.gonderen.get(e.sender) ?? []; // this sender's reports: every comparison below but the text's
  const r = e.report, out = [];
  const ekle = (kod, metin) => out.push({ kod, metin });
  if (!(r.tur in TEMEL)) ekle('bilinmeyen-tur', `Uygulamada olmayan durum türü: "${r.tur ?? '—'}"`);
  // a call tapped in the official app always carries exactly the table's urgency; only typed calls (the phone's
  // model) may differ, and then only to be more urgent
  else if (r.kaynak !== 'telefon-modeli' && r.tur !== 'iptal' && r.aciliyet !== kuralAciliyet(r.tur, r.ozel ?? []))
    ekle('kural-disi', 'Aciliyet uygulamanın kuralıyla tutmuyor: değiştirilmiş bir uygulamadan gelmiş olabilir');
  const ayni = tum.filter((o) => o !== e && o.sender === e.sender && !EK.includes(o.report.tur) && Math.abs(o.sentAt - e.sentAt) < SAAT);
  if (!EK.includes(r.tur) && ayni.length >= 3) ekle('cok-cagri', `Aynı cihazdan bir saat içinde ${ayni.length + 1} çağrı`);
  // a correction withdraws the sender's call just before it, not every earlier call of theirs
  const cagrilari = tum.filter((o) => o.sender === e.sender && !EK.includes(o.report.tur));
  const sonraki = cagrilari.filter((o) => o.sentAt > e.sentAt).reduce((m, o) => Math.min(m, o.sentAt), Infinity);
  if (!EK.includes(r.tur) && tum.some((o) => o.sender === e.sender && o.report.tur === 'iptal' && o.sentAt > e.sentAt && o.sentAt < sonraki))
    ekle('iptal-edildi', 'Gönderen sonradan "yanlışlıkla gönderdim / yardım gerekmiyor" dedi');
  // the phone's model read the text (r.okuma): text that is no call for help at all is a sign of a joke or a forgery.
  // Only a sign: a real caller may write badly, so the call stays listed with its urgency.
  if (/^(Apple )?(arm64|x86_64|i386)$|sdk_gphone|google_sdk|Emulator|Android SDK built for/i.test(r.cihaz?.model ?? ''))
    ekle('test-cihazi', `Simülatör ya da emülatörden gönderilmiş (${r.cihaz.model}): gerçek bir telefon değil`);
  const o = r.okuma;
  if (o && r.metin && !EK.includes(r.tur) && r.tur !== 'guvende') {
    const adresVar = [o.il, o.ilce, o.mahalle, o.sokak, o.bina].some(Boolean);
    if (o.tur === 'alakasiz')
      ekle('metin-ilgisiz', 'Yazılan metin bir yardım çağrısına benzemiyor (telefonun dil modeli: ilgisiz mesaj); şaka ya da sahte olabilir');
    else if (o.tur === 'bilgi' && !adresVar)
      ekle('metin-istek-yok', 'Yazıda yardım isteği ya da adres yok (telefonun dil modeli: bilgi); seçilen durumla birlikte değerlendirin');
    else if (o.tur in TEMEL && !EK.includes(o.tur) && o.tur !== r.tur && r.secim?.tur)
      ekle('tur-farki', `Seçilen durum ile yazı farklı: seçilen "${TUR_AD[r.tur] ?? r.tur}", yazıdan anlaşılan "${TUR_AD[o.tur] ?? o.tur}"`);
  }
  const metin = metinAnahtari(r);
  if (metin.length >= 10) {
    const cihaz = new Set((dizin.metin.get(metin) ?? []).filter((o) => Math.abs(o.sentAt - e.sentAt) < SAAT / 2).map((o) => o.sender));
    if (cihaz.size >= 3) ekle('kopya-metin', `Aynı metin yarım saatte ${cihaz.size} farklı cihazdan geldi: toplu sahte çağrı olabilir`);
  }
  if (e.saatSupheli) ekle('saat-supheli', `Gönderenin telefon saati tutmuyor (çağrıdaki saat ${saatTR(e.sentAt)}): saat sıfırlanmış bir telefon ya da önceden üretilmiş bir zarf olabilir; sırası kuruma ulaştığı ana göre`);
  if (e.hazir) ekle('hazir-zarf', 'Zarfın iş kanıtı başka bir gün için üretilmiş: önceden hazırlanmış toplu sahte çağrı olabilir');
  if (!EK.includes(r.tur) && !r.konum && !sonKonum(e, tum)) ekle('konum-yok', 'Konum yok (izin verilmemiş ya da GPS alınamamış)');
  else if (r.konum?.dogruluk_m > 1000) ekle('konum-belirsiz', `Konum belirsiz (±${Math.round(r.konum.dogruluk_m)} m)`);
  return out;
}

// Plain Turkish for the dispatcher (the app's own words for each situation)
const TUR_AD = { enkaz: 'Enkaz altında', saglik: 'Yaralı', yangin: 'Yangın / gaz', yardim: 'Başka afet acili',
  guvende: 'Güvende', iptal: 'İptal', kayip: 'Kayıp kişi', barinma: 'Barınma', gida_su: 'Gıda / su', bilgi: 'Bilgi', alakasiz: 'İlgisiz mesaj' };
const saatTR = (t) => new Date(t).toLocaleString('tr-TR', { timeZone: 'Europe/Istanbul' });

// Province boundaries (Natural Earth admin-1, public domain; coordinates rounded to ~100 m).
const IL_SINIR = JSON.parse(readFileSync(new URL('./il-sinirlari.json', import.meta.url), 'utf8'));
const katla = (s) => String(s ?? '').toLocaleLowerCase('tr').normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/ı/g, 'i').trim();
const IL_AD = new Map(Object.keys(IL_SINIR).map((ad) => [katla(ad), ad]));
export const IL_ADLARI = Object.keys(IL_SINIR);
// The province a point lies in (even-odd over every ring of the province), or null outside Türkiye.
export function ilBul(enlem, boylam) {
  for (const [ad, halkalar] of Object.entries(IL_SINIR)) {
    let ic = false;
    for (const h of halkalar) for (let i = 0, j = h.length - 1; i < h.length; j = i++) {
      const [xi, yi] = h[i], [xj, yj] = h[j];
      if ((yi > enlem) !== (yj > enlem) && boylam < ((xj - xi) * (enlem - yi)) / (yj - yi) + xi) ic = !ic;
    }
    if (ic) return ad;
  }
  return null;
}
export const ilAdi = (s) => IL_AD.get(katla(s)) ?? null;
// HTTP front of the protocol, for tests and for other servers to build on. Gateways (any phone with internet): POST
// /v1/acil (raw envelope -> raw 16-byte receipt), POST /v1/acil/toplu (a batch) and GET /v1/duyuru (current signed
// announcements, hex, JSON). With `token`: GET /v1/acil (JSON) and POST /v1/duyuru (text -> signed announcement). It
// has no pages: the dispatchers' panels, accounts and TLS belong to the authority's server.
export function gatewayServer(authority, { token = null } = {}) {
  const yetkili = (req) => {
    const got = Buffer.from(String(req.headers.authorization ?? '').replace(/^Bearer /, '')), want = Buffer.from(token ?? '');
    return want.length > 0 && got.length === want.length && timingSafeEqual(got, want);
  };
  const oku = (req, sinir) => new Promise((ok, red) => {
    const parts = [];
    let size = 0;
    req.on('error', red);
    req.on('data', (c) => { size += c.length; if (size > sinir) { red(new RangeError('too large')); req.destroy(); } else parts.push(c); });
    req.on('end', () => ok(Buffer.concat(parts)));
  });
  // No request may stop the server: uploads from every other gateway depend on it.
  return createServer((req, res) => {
    yonet(req, res).catch((e) => {
      console.error(`${new Date().toISOString()} istek hatası: ${e?.message}`);
      if (!res.headersSent) res.writeHead(500); res.end();
    });
  });
  async function yonet(req, res) {
    const path = new URL(req.url, 'http://x').pathname, ham = { 'content-type': 'application/octet-stream' }, json = { 'content-type': 'application/json; charset=utf-8' };
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (path === '/v1/acil' && req.method === 'POST') {
      const receipt = authority.receive(await oku(req, MAX_REPORT));
      if (!receipt) return res.writeHead(422).end();
      await authority.kalici(); // only now may the phone drop its copy
      return res.writeHead(200, ham).end(receipt);
    }
    if (path === '/v1/acil/toplu' && req.method === 'POST') {
      const b = await oku(req, TOPLU_BAYT);
      let zarflar;
      try { zarflar = topluCoz(b); } catch { return res.writeHead(400).end(); }
      const yanit = topluYanit(zarflar.map((z) => authority.receive(Buffer.from(z))));
      await authority.kalici();
      return res.writeHead(200, ham).end(yanit);
    }
    if (path === '/v1/duyuru' && req.method === 'GET')
      return res.writeHead(200, json).end(JSON.stringify(authority.notices.map((n) => n.frame.toString('hex'))));
    if (!yetkili(req)) return res.writeHead(path.startsWith('/v1/') ? 401 : 404).end();
    if (path === '/v1/acil' && req.method === 'GET')
      return res.writeHead(200, json).end(JSON.stringify(authority.reports.map(({ receipt, key, ...r }) => r)));
    if (path === '/v1/duyuru' && req.method === 'POST') {
      const metin = (await oku(req, MAX_REPORT)).toString('utf8');
      let frame;
      try { frame = authority.announce(metin); } catch (e) { return res.writeHead(400).end(String(e.message)); }
      return res.writeHead(200, json).end(JSON.stringify({ frame: frame.toString('hex') }));
    }
    res.writeHead(404).end();
  }
}

// What a phone does once it has internet: post the envelope, return the receipt (or null to retry later)...
export const httpUplink = (url) => async (envelope) => {
  const res = await fetch(url, { method: 'POST', body: envelope, headers: { 'content-type': 'application/octet-stream' } });
  // 422: refused for good (empty receipt: drop it); anything else is a network problem (null: retry later)
  if (res.status === 422) return Buffer.alloc(0);
  return res.ok ? Buffer.from(await res.arrayBuffer()) : null;
};
// The same, batched: envelopes handed in within `bekleMs` go in one request to /v1/acil/toplu (a satellite link pays
// its round trip once per batch, not once per call). A server without the batch endpoint (404) gets single posts.
export function httpUplinkToplu(url, { bekleMs = 250, adet = 200 } = {}) {
  const tek = httpUplink(url), kuyruk = [];
  let zamanlayici = null, topluYok = false;
  async function bosalt() {
    zamanlayici = null;
    const parti = kuyruk.splice(0, adet);
    if (kuyruk.length) zamanlayici = setTimeout(bosalt, 0);
    if (topluYok) return parti.forEach(({ env, ok, hata }) => tek(env).then(ok, hata));
    try {
      const res = await fetch(url.replace(/\/v1\/acil$/, '') + '/v1/acil/toplu', { method: 'POST', body: topluKodla(parti.map((p) => p.env)),
        headers: { 'content-type': 'application/octet-stream' } });
      if (res.status === 404 || res.status === 405) { topluYok = true; return parti.forEach(({ env, ok, hata }) => tek(env).then(ok, hata)); }
      if (!res.ok) return parti.forEach(({ ok }) => ok(null));
      const sonuc = topluYanitCoz(Buffer.from(await res.arrayBuffer()), parti.length);
      parti.forEach(({ ok }, i) => ok(sonuc[i]));
    } catch { parti.forEach(({ ok }) => ok(null)); } // no network: every envelope is retried on a later tick
  }
  return (env) => new Promise((ok, hata) => {
    kuyruk.push({ env, ok, hata });
    if (kuyruk.length >= adet) { clearTimeout(zamanlayici); zamanlayici = setTimeout(bosalt, 0); }
    else if (!zamanlayici) zamanlayici = setTimeout(bosalt, bekleMs);
  });
}
// ...and fetch the current announcements to carry into the mesh.
export const httpDownlink = (url) => async () => {
  const res = await fetch(url);
  return res.ok ? (await res.json()).map((h) => Buffer.from(h, 'hex')) : [];
};
