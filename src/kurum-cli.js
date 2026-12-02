#!/usr/bin/env node
// Kurum (112, AFAD, belediye, pilot ortağı) ve kök onay makamı için komutlar. Kurumun kendi bilgisayarında çalışır:
// özel anahtarlar bu makineden hiç çıkmaz.
//
//   node src/kurum-cli.js anahtar <klasör> <sunucu adresi>
//       Mühür (X25519) ve duyuru imza (Ed25519) anahtarlarını üretir, <klasör>/kurum-anahtar.json'a yazar
//       (yalnız sahibi okuyabilir) ve telefonlara verilecek "kurum kodu"nu basar.
//   node src/kurum-cli.js kok <klasör>
//       Kök onay anahtarını üretir (yetkili makam; ör. AFAD). Açık yarısı uygulamaya gömülür. Özel yarısı
//       çevrimdışı saklanır: elinde olan, telefonların güveneceği kurum kodlarını üretebilir.
//   node src/kurum-cli.js onayla <kök klasörü> <kurum klasörü> "<kurum adı>"
//       Kurumun kodunu kökle onaylar; telefonlar yalnız onaylı kodu kabul eder. Kod kurum klasörüne de yazılır.
//   node src/kurum-cli.js sunucu <klasör> [port]
//       Kurum sunucusunu başlatır: çağrılar <klasör>/cagrilar.jsonl'a yazılır, pano /pano adresindedir.
//       Pano anahtarı KURUM_PANO_ANAHTARI ortam değişkeninden okunur; yoksa üretilip bir kez basılır.
//       TLS (https) önündeki ters vekil sunucunun (nginx, Caddy) işidir. <klasör>/paneller.json varsa il panelleri de açılır.
//   node src/kurum-cli.js panel <klasör> "<panel adı>" <il>[,<il>...]
//       Merkez sunucuya bir il paneli ekler (ör. "Hatay" Hatay): o panel yalnız kendi illerindeki çağrıları görür,
//       duyuru imzalayamaz. Panel anahtarı bir kez basılır; paneller.json'a yazılır.
//   node src/kurum-cli.js lisans <lisans anahtarı klasörü> <kurum klasörü> "<lisans sahibi>" <panel sayısı> <YYYY-AA-GG>
//       Merkez sunucuya lisans yazar (<kurum klasörü>/lisans.txt): kaç şehir paneli açabileceği, ne zamana kadar.
//       Çağrılar lisansa bağlı değildir; lisans yalnız şehir paneli açmayı sınırlar.
//   node src/kurum-cli.js kok-sifrele <kök klasörü> <hedef .enc dosyası>
//       Kök anahtarı parolayla şifreler (scrypt + AES-256-GCM), çözerek doğrular. Düz dosyayı silmez (KOK-USB.bat siler).
//   onayla komutu kök klasörü yerine .enc dosyasını da alır; parolayı sorar.
import { mkdirSync, readFileSync, writeFileSync, existsSync, chmodSync } from 'node:fs';
import { join } from 'node:path';
import { randomBytes, scryptSync, createCipheriv, createDecipheriv } from 'node:crypto';
import { createIdentity, createSigner } from './crypto.js';
import { createAuthority, gatewayServer, kurumKoduOnayla, ilAdi, panelOzeti } from './kurum.js';
import { lisansAc, lisansYaz, lisansImzaci } from './lisans.js';

const [komut, klasor, arg] = process.argv.slice(2);
const dosya = (k) => join(k, 'kurum-anahtar.json');
const kokDosya = (k) => join(k, 'kok-anahtar.json');
const gizliYaz = (yol, nesne) => {
  writeFileSync(yol, JSON.stringify(nesne, null, 1), { mode: 0o600 });
  try { chmodSync(yol, 0o600); } catch { /* Windows: dosya izinlerini klasör ACL'si belirler */ }
};
const b64 = (b) => Buffer.from(b).toString('base64');

// Root key at rest: scrypt (N=2^17) derives the key from the passphrase; AES-256-GCM detects a wrong passphrase.
const SCRYPT = { N: 2 ** 17, r: 8, p: 1, maxmem: 256 * 1024 * 1024 };
function sifrele(duz, parola) {
  const tuz = randomBytes(16), iv = randomBytes(12), c = createCipheriv('aes-256-gcm', scryptSync(parola, tuz, 32, SCRYPT), iv);
  const govde = Buffer.concat([c.update(duz), c.final()]);
  return JSON.stringify({ surum: 1, kdf: 'scrypt', N: SCRYPT.N, tuz: b64(tuz), iv: b64(iv), etiket: b64(c.getAuthTag()), veri: b64(govde) });
}
function coz(metin, parola) {
  const e = JSON.parse(metin), d = createDecipheriv('aes-256-gcm',
    scryptSync(parola, Buffer.from(e.tuz, 'base64'), 32, { ...SCRYPT, N: e.N }), Buffer.from(e.iv, 'base64'));
  d.setAuthTag(Buffer.from(e.etiket, 'base64'));
  try { return Buffer.concat([d.update(Buffer.from(e.veri, 'base64')), d.final()]); } catch { throw new Error('parola yanlış'); }
}
// Piped input (tests, scripts): one line per answer, even when several arrive in one chunk.
let tampon = '';
const satir = () => new Promise((ok) => {
  const ver = () => { const i = tampon.indexOf('\n'); if (i < 0) return false; ok(tampon.slice(0, i).replace(/\r$/, '')); tampon = tampon.slice(i + 1); return true; };
  if (ver()) return;
  const d = (c) => { tampon += c; if (ver()) { process.stdin.off('data', d); process.stdin.pause(); } };
  process.stdin.setEncoding('utf8'); process.stdin.on('data', d); process.stdin.resume();
});
// Reads a passphrase without echoing it (falls back to a plain line when stdin is not a terminal).
function parolaSor(soru) {
  return new Promise((ok) => {
    process.stdout.write(soru);
    const g = process.stdin; let s = '';
    if (!g.isTTY) return satir().then(ok); // piped (tests, scripts): one line per answer
    g.setRawMode(true); g.resume(); g.setEncoding("utf8");
    const dinle = (ch) => {
      if (ch === "\r" || ch === "\n") { g.setRawMode(false); g.pause(); g.off("data", dinle); process.stdout.write("\n"); ok(s); }
      else if (ch === "\u0003") process.exit(130);
      else if (ch === "\b" || ch === "\u007f") s = s.slice(0, -1);
      else s += ch;
    };
    g.on('data', dinle);
  });
}

function kod(anahtar, adres) {
  return `${b64(anahtar.muhurAcik)};${b64(anahtar.imzaAcik)};${adres}`;
}

if (komut === 'anahtar' && klasor && arg) {
  if (!/^https?:\/\//.test(arg)) throw new Error('sunucu adresi http(s):// ile başlamalı');
  mkdirSync(klasor, { recursive: true });
  if (existsSync(dosya(klasor))) throw new Error(`${dosya(klasor)} zaten var: mevcut anahtarın üzerine yazılmaz`);
  const muhur = createIdentity(), imza = createSigner();
  const kayit = { surum: 1, adres: arg.replace(/\/$/, ''), muhurGizli: b64(muhur.secret), imzaGizli: b64(imza.secret),
    muhurAcik: b64(muhur.pub), imzaAcik: b64(imza.pub), olusturma: new Date().toISOString() };
  gizliYaz(dosya(klasor), kayit);
  console.log(`Anahtarlar yazıldı: ${dosya(klasor)}  (yedekleyin; kaybolursa telefonlardaki kod değişmek zorunda kalır)\n`);
  console.log('Telefonlar bu kodu ancak kök onayından sonra kabul eder. Onay (kök anahtarın sahibi çalıştırır):');
  console.log(`  node src/kurum-cli.js onayla <kök klasörü> ${klasor} "<kurum adı>"\n`);
  console.log('Onaysız kod:\n');
  console.log(kod({ muhurAcik: muhur.pub, imzaAcik: imza.pub }, kayit.adres));
} else if (komut === 'kok' && klasor) {
  mkdirSync(klasor, { recursive: true });
  if (existsSync(kokDosya(klasor))) throw new Error(`${kokDosya(klasor)} zaten var: mevcut kökün üzerine yazılmaz`);
  const kok = createSigner();
  gizliYaz(kokDosya(klasor), { surum: 1, kokGizli: b64(kok.secret), kokAcik: b64(kok.pub), olusturma: new Date().toISOString() });
  console.log(`Kök anahtar yazıldı: ${kokDosya(klasor)}  (çevrimdışı yedekleyin; ağa bağlı makinede kalmamalı)\n`);
  console.log('Uygulamaya gömülecek kök açık anahtarı:\n');
  console.log(b64(kok.pub));
} else if (komut === 'kok-sifrele' && klasor && arg) {
  const duz = readFileSync(kokDosya(klasor));
  const p1 = await parolaSor('Kök anahtar parolası (en az 12 karakter): ');
  if (p1.length < 12) throw new Error('parola en az 12 karakter olmalı');
  if (p1 !== await parolaSor('Parola (tekrar): ')) throw new Error('parolalar aynı değil');
  const sifreli = sifrele(duz, p1);
  if (!coz(sifreli, p1).equals(duz)) throw new Error('doğrulama başarısız');
  writeFileSync(arg, sifreli);
  console.log(`Şifreli kök anahtar yazıldı ve doğrulandı: ${arg}`);
} else if (komut === 'panel' && klasor && arg && process.argv[5]) {
  const iller = process.argv[5].split(',').map((x) => [x, ilAdi(x)]);
  const yok = iller.filter(([, a]) => !a).map(([x]) => x);
  if (yok.length) throw new Error(`bilinmeyen il: ${yok.join(', ')}`);
  const yol = join(klasor, 'paneller.json');
  const liste = existsSync(yol) ? JSON.parse(readFileSync(yol, 'utf8')) : [];
  if (liste.some((p) => p.ad === arg)) throw new Error(`"${arg}" paneli zaten var`);
  const token = randomBytes(18).toString('base64url');
  liste.push({ ad: arg, iller: iller.map(([, a]) => a), ozet: panelOzeti(token), olusturma: new Date().toISOString() });
  gizliYaz(yol, liste);
  console.log(`"${arg}" paneli eklendi (${iller.map(([, a]) => a).join(', ')}). Panel anahtarı (bir kez gösterilir):
${token}`);
} else if (komut === 'lisans' && klasor && arg && process.argv[5] && process.argv[6] && process.argv[7]) {
  const l = JSON.parse(readFileSync(join(klasor, 'lisans-anahtar.json'), 'utf8'));
  const metin = lisansYaz({ kurum: process.argv[5], panel: Number(process.argv[6]), bitis: process.argv[7] },
    lisansImzaci(Buffer.from(l.gizli, 'base64')));
  if (!lisansAc(metin, [l.acik])) throw new Error('lisans doğrulanamadı');
  writeFileSync(join(arg, 'lisans.txt'), metin + '\n');
  console.log(`Lisans yazıldı: ${join(arg, 'lisans.txt')} (${process.argv[5]}, ${process.argv[6]} şehir paneli, son gün ${process.argv[7]})`);
} else if (komut === 'onayla' && klasor && arg && process.argv[5]) {
  const k = klasor.endsWith('.enc')
    ? JSON.parse(coz(readFileSync(klasor, 'utf8'), await parolaSor('Kök anahtar parolası: ')).toString('utf8'))
    : JSON.parse(readFileSync(kokDosya(klasor), 'utf8'));
  // <kurum> is the authority's key folder, or only its unapproved code (a .txt file the authority sent: its secret
  // halves never leave its server)
  const klasorMu = existsSync(dosya(arg)), kurumYolu = klasorMu ? dosya(arg) : arg;
  const kayit = klasorMu ? JSON.parse(readFileSync(kurumYolu, 'utf8')) : (() => {
    const [muhurAcik, imzaAcik, adres, fazla] = readFileSync(arg, 'utf8').trim().split(';');
    if (!muhurAcik || !imzaAcik || !adres || fazla !== undefined) throw new Error(`${arg}: onaysız kurum kodu değil (mühür;imza;adres)`);
    return { muhurAcik, imzaAcik, adres };
  })();
  const onayli = kurumKoduOnayla({ muhur: Buffer.from(kayit.muhurAcik, 'base64'), imza: Buffer.from(kayit.imzaAcik, 'base64'),
    adres: kayit.adres, ad: process.argv[5] }, createSigner(Buffer.from(k.kokGizli, 'base64')));
  if (klasorMu) gizliYaz(kurumYolu, { ...kayit, onayliKod: onayli });
  else writeFileSync(arg.replace(/(\.txt)?$/, '-onayli.txt'), onayli + '\n');
  console.log('Telefonlara verilecek onaylı kurum kodu:\n');
  console.log(onayli);
} else if (komut === 'sunucu' && klasor) {
  const k = JSON.parse(readFileSync(dosya(klasor), 'utf8'));
  const kurum = createAuthority({
    identity: createIdentity(Buffer.from(k.muhurGizli, 'base64')),
    signer: createSigner(Buffer.from(k.imzaGizli, 'base64')),
    log: join(klasor, 'cagrilar.jsonl'),
    // KVKK: calls are deleted after KURUM_SAKLAMA_GUN days (30 unless set; 0 keeps everything)
    saklamaMs: Number(process.env.KURUM_SAKLAMA_GUN ?? 30) * 86400000 || null,
    onReport: (e) => console.log(`${new Date().toISOString()} ÇAĞRI aciliyet=${e.report.aciliyet ?? '?'} tür=${e.report.tur ?? '?'} kişi=${e.report.kisi ?? '?'}`),
  });
  // the central desk's key: KURUM_PANO_ANAHTARI, else <klasör>/pano-anahtari.txt; created there on first start
  const tYol = join(klasor, 'pano-anahtari.txt');
  let token = process.env.KURUM_PANO_ANAHTARI || (existsSync(tYol) ? readFileSync(tYol, 'utf8').trim() : '');
  if (!token) {
    token = randomBytes(18).toString('base64url'); writeFileSync(tYol, token + '\n', { mode: 0o600 });
    console.log(`Merkez pano anahtarı üretildi (${tYol}): ${token}`);
  }
  const port = Number(arg ?? 8080);
  const pYol = join(klasor, 'paneller.json'), paneller = existsSync(pYol) ? JSON.parse(readFileSync(pYol, 'utf8')) : [];
  const lYol = join(klasor, 'lisans.txt'), lisans = existsSync(lYol) ? lisansAc(readFileSync(lYol, 'utf8')) : null;
  if (existsSync(lYol) && !lisans) console.log('UYARI: lisans.txt imzası geçersiz; şehir paneli açılamaz.');
  gatewayServer(kurum, { token, paneller, lisans, panelKaydet: (l) => gizliYaz(pYol, l) }).listen(port, () => {
    console.log(lisans ? `Lisans: ${lisans.kurum}, ${lisans.panel} şehir paneli, son gün ${lisans.bitis}${lisans.gecerli ? '' : ' (SÜRESİ DOLDU)'}` : 'Lisans yok: şehir paneli açılamaz.');
    if (paneller.length) console.log(`Şehir panelleri: ${paneller.map((p) => p.ad).join(', ')}`);
    console.log(`Kurum sunucusu ${port} portunda. Pano: http://localhost:${port}/pano?t=<pano anahtarı>`);
    console.log(k.onayliKod ? `Kurum kodu: ${k.onayliKod}` : 'Kurum kodu henüz kökle onaylanmadı (onayla komutu); telefonlar onaysız kodu kabul etmez.');
    console.log(`Kayıtlı çağrı: ${kurum.reports.length}`);
  });
} else {
  console.log('kullanım:\n  node src/kurum-cli.js anahtar <klasör> <sunucu adresi>\n  node src/kurum-cli.js kok <klasör>\n'
    + '  node src/kurum-cli.js onayla <kök klasörü> <kurum klasörü> "<kurum adı>"\n  node src/kurum-cli.js sunucu <klasör> [port]');
  process.exit(2);
}
