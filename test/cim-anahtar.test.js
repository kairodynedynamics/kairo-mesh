// A Çağrı İşlem Merkezi holds its own key (never the authority's), field-kit codes expire and can be withdrawn one by one.
import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes, createHash } from 'node:crypto';
import { createIdentity, createSigner, seal, addWork } from '../src/crypto.js';
import { createAuthority, kitKoduImzala, kitKoduAc, kitIptalMetinleri, cimDuyuruMetni, cimKaldirMetni, cagriAnahtari,
  topluYanit, topluYanitCoz, BEKLE } from '../src/kurum.js';
import { cimBul } from '../src/node.js';
import { world } from './world.js';

const RAPOR = { v: 1, tur: 'enkaz', aciliyet: 1, kisi: 2, konum: { enlem: 37.5753, boylam: 36.9228, dogruluk_m: 9 } };
const zarfOzet = (b) => createHash('sha256').update(b).digest('hex');
const settle = () => new Promise((res) => setTimeout(res, 20));
const meet = async (w, pairs, rounds = 4) => {
  for (const [a, b] of pairs) w.link(a, b);
  await w.run(rounds);
  for (const [a, b] of pairs) w.link(a, b, false);
};
// one call, sealed twice with one receipt, as sendEmergency does
function ikiKopya(gonderen, afadPub, cimPub, rapor = RAPOR) {
  const receipt = randomBytes(16), t = Buffer.alloc(8);
  t.writeBigUInt64BE(BigInt(Date.now()));
  const govde = Buffer.concat([receipt, t, Buffer.from(JSON.stringify(rapor))]);
  return { receipt, afad: addWork(seal(gonderen, afadPub, govde)), cim: addWork(seal(gonderen, cimPub, govde)) };
}

test('kit kodu: signed per person with an end date; any changed field, a foreign key or an expired code is refused', () => {
  const imza = createSigner(), baska = createSigner(), bitis = Date.now() + 30 * 86400000;
  const k = { id: 'a1b2c3d4e5f6', ad: 'Ayşe Yılmaz telefonu', adres: 'http://192.168.50.10:8090/', cim: 'maras-stadyum', bitis };
  const kod = kitKoduImzala(k, imza);
  assert.deepEqual(kitKoduAc(kod, imza.pub), { ...k, adres: 'http://192.168.50.10:8090' });
  assert.equal(kitKoduAc(kod, baska.pub), null);
  for (const [a, b] of [['a1b2c3d4e5f6', 'a1b2c3d4e5f7'], ['Ayşe', 'Ali'], ['192.168.50.10', '10.0.0.66'], ['maras-stadyum', 'hatay-1'], [String(bitis), String(bitis + 1)]])
    assert.equal(kitKoduAc(kod.replace(a, b), imza.pub), null, `${a} değişti`);
  assert.equal(kitKoduAc(kod, imza.pub, bitis), null, 'süresi doldu');
  assert.equal(kitKoduAc(kod.split(';').slice(0, 6).join(';'), imza.pub), null, 'imzasız');
  assert.equal(kitKoduAc('KAIROKIT1;Eski;;' + 'A'.repeat(88), imza.pub), null, 'süresiz eski biçim');
  assert.throws(() => kitKoduImzala({ ...k, id: 'xyz' }, imza));
  assert.throws(() => kitKoduImzala({ ...k, ad: 'a;b' }, imza));
  assert.throws(() => kitKoduImzala({ ...k, cim: 'Büyük Harf' }, imza));
});

test('kit iptali: withdrawn ids are split into notices that each fit the 600-byte limit', () => {
  const idler = Array.from({ length: 120 }, () => randomBytes(6).toString('hex'));
  const m = kitIptalMetinleri([...idler, 'gecersiz']);
  assert.ok(m.length > 1);
  for (const x of m) assert.ok(Buffer.byteLength(x) <= 600 && x.startsWith('#kitiptal1;'));
  assert.deepEqual(m.flatMap((x) => x.slice(11).split(',')), idler);
});

test('ÇİM anahtarı: a ÇİM opens only what is sealed to it; the Merkez opens both copies and counts the call once', () => {
  const afad = createIdentity(), cimKey = createIdentity(), gonderen = createIdentity();
  const merkez = createAuthority({ identity: afad, ekKimlikler: () => [cimKey] });
  const cim = createAuthority({ identity: cimKey });
  const c = ikiKopya(gonderen, afad.pub, cimKey.pub);
  // the ÇİM cannot read the authority's copy: it is kept for the Merkez, not refused
  assert.deepEqual(cim.al(c.afad), { acilamadi: true });
  const r1 = cim.al(c.cim);
  assert.deepEqual(r1.receipt, c.receipt);
  const key = cagriAnahtari(gonderen.pub, c.receipt);
  assert.equal(r1.key, key);
  // both copies reach the Merkez (one through a phone, one forwarded by the ÇİM): one call, same key as the ÇİM's
  assert.deepEqual(merkez.receive(c.afad), c.receipt);
  assert.deepEqual(merkez.receive(c.cim), c.receipt);
  assert.equal(merkez.reports.length, 1);
  assert.equal(merkez.reports[0].key, key);
  assert.equal(merkez.cagriOf(zarfOzet(c.cim)), key);
  // another ÇİM's key opens nothing here
  assert.deepEqual(createAuthority({ identity: createIdentity() }).al(c.cim), { acilamadi: true });
  // the same receipt from another sender is another call (a copied receipt cannot hide a real call)
  const sahte = ikiKopya(createIdentity(), afad.pub, cimKey.pub);
  merkez.receive(sahte.afad);
  assert.equal(merkez.reports.length, 2);
});

test('ÇİM anahtarı: calls the Merkez opened reach the ÇİM once, checked like an envelope', () => {
  const afad = createIdentity(), cimKey = createIdentity(), gonderen = createIdentity();
  const merkez = createAuthority({ identity: afad, ekKimlikler: () => [cimKey] });
  const cim = createAuthority({ identity: cimKey });
  const c = ikiKopya(gonderen, afad.pub, cimKey.pub);
  merkez.receive(c.afad);
  const e = merkez.disaVer(merkez.reports[0].key);
  assert.equal(cim.disaridan(e), true);
  assert.equal(cim.disaridan(e), false);
  cim.al(c.cim); // its own copy arrives later through a kit: still one call
  assert.equal(cim.reports.length, 1);
  assert.equal(cim.disaridan({ ...e, key: 'x' }), false);
  assert.equal(cim.disaridan({ ...e, key: 'ab'.repeat(32), report: 'yok' }), false);
  assert.equal(cim.disaridan({ ...e, key: 'cd'.repeat(32), report: { tur: 'enkaz', ozel: 'x' } }), false, 'same sender and receipt');
});

test('toplu yanıt: "kept, retry later" is its own status, so a kit neither drops the call nor counts it delivered', () => {
  const r = randomBytes(16);
  assert.deepEqual(topluYanitCoz(topluYanit([r, BEKLE, null]), 3), [r, null, Buffer.alloc(0)]);
});

test('cimBul: the nearest ÇİM whose radius covers the caller, as the server assigns calls', () => {
  const l = [{ id: 'a', enlem: 37.57, boylam: 36.92, yaricapKm: 3 }, { id: 'b', enlem: 37.60, boylam: 36.92, yaricapKm: 10 }];
  assert.equal(cimBul(l, 37.575, 36.92).id, 'a');
  assert.equal(cimBul(l, 37.65, 36.92).id, 'b');
  assert.equal(cimBul(l, 38.5, 36.92), null);
  assert.equal(cimBul(l, undefined, 36.92), null);
});

test('düğüm: a phone in a ÇİM area seals its call to the ÇİM too; a kit hands it to the offline ÇİM and the caller hears', async () => {
  let w;
  const afad = createIdentity(), signer = createSigner(), cimKey = createIdentity();
  const merkez = createAuthority({ identity: afad, signer, ekKimlikler: () => [cimKey], now: () => w.clock.t });
  const cim = createAuthority({ identity: cimKey, now: () => w.clock.t });
  const gelen = [];
  // the kit's uplink is the ÇİM on the site network: it opens the ÇİM copy and keeps the authority's for later
  w = world(['ayse', 'kit'], 0, 1, { authority: afad.pub, authoritySign: signer.pub,
    uplink: async (env) => { const r = cim.al(env); return r.receipt ?? (r.acilamadi ? null : Buffer.alloc(0)); },
    onAnnouncement: (n, d) => gelen.push([n, d.text]) });
  const notice = merkez.announce(cimDuyuruMetni({ id: 'maras', enlem: 37.57, boylam: 36.92, yaricapKm: 3, pub: cimKey.pub, ad: 'Maraş Stadyum' }), 30 * 86400000);
  for (const n of ['ayse', 'kit']) w.nodes[n].receive(notice);
  assert.deepEqual(w.nodes.ayse.cimler.map((c) => c.id), ['maras']);
  const c = cimBul(w.nodes.ayse.cimler, RAPOR.konum.enlem, RAPOR.konum.boylam);
  assert.equal(c.id, 'maras');
  const id = w.nodes.ayse.sendEmergency(RAPOR, c.pub);
  assert.equal(w.nodes.ayse.carrying, 2, 'two envelopes, one per recipient');
  w.online.add('kit');
  await meet(w, [['ayse', 'kit']], 6);
  await settle();
  await meet(w, [['ayse', 'kit']], 4);
  assert.equal(cim.reports.length, 1, 'the ÇİM read it without internet');
  assert.deepEqual(cim.reports[0].report, RAPOR);
  assert.deepEqual(w.delivered.ayse, [id], 'the caller hears once, under the id it was given');
  // the authority's copy travels on to the Merkez: delivering one copy does not stop the other
  assert.equal(w.nodes.ayse.carrying + w.nodes.kit.carrying >= 1, true);
  // a forged ÇİM notice (another signer) and a withdrawal
  const sahte = createAuthority({ identity: createIdentity(), signer: createSigner() });
  w.nodes.ayse.receive(sahte.announce(cimDuyuruMetni({ id: 'kotu', enlem: 37.57, boylam: 36.92, yaricapKm: 50, pub: createIdentity().pub, ad: 'Sahte' })));
  assert.deepEqual(w.nodes.ayse.cimler.map((x) => x.id), ['maras']);
  w.clock.t += 1000;
  w.nodes.ayse.receive(merkez.announce(cimKaldirMetni('maras'), 30 * 86400000));
  assert.deepEqual(w.nodes.ayse.cimler, []);
  assert.ok(gelen.every(([, t]) => t.startsWith('#')));
});

test('düğüm: machine notices never push out the announcements people read', () => {
  let t = 1_800_000_000_000;
  const signer = createSigner(), kurum = createAuthority({ identity: createIdentity(), signer, now: () => t });
  const w = world(['ayse'], 0, 1, { authority: kurum.pub, authoritySign: signer.pub });
  w.clock.t = t;
  const okunan = kurum.announce('Su dağıtımı 14:00', 3600000);
  for (let i = 0; i < 40; i++) w.nodes.ayse.receive(kurum.announce(cimKaldirMetni(`cim-${i}`), 30 * 86400000));
  w.nodes.ayse.receive(okunan);
  assert.ok(w.nodes.ayse.notices.some((f) => f.equals(okunan)));
});

test('düğüm: an upload that gets no answer waits before the next try instead of resending every tick', async () => {
  let w, deneme = 0;
  const kurum = createIdentity();
  w = world(['kit'], 0, 1, { authority: kurum.pub, uplink: async () => { deneme++; return null; } });
  w.online.add('kit');
  w.nodes.kit.sendEmergency(RAPOR);
  await w.run(10); // 20 s
  await settle();
  assert.equal(deneme, 1);
  await w.run(6);
  await settle();
  assert.equal(deneme, 2);
});

test('düğüm: a call sent before the phone knew its ÇİM gets the ÇİM copy when the notice arrives', async () => {
  let w;
  const afad = createIdentity(), signer = createSigner(), cimKey = createIdentity();
  const merkez = createAuthority({ identity: afad, signer, now: () => w.clock.t });
  const cim = createAuthority({ identity: cimKey, now: () => w.clock.t });
  w = world(['ayse', 'kit'], 0, 1, { authority: afad.pub, authoritySign: signer.pub,
    uplink: async (env) => { const r = cim.al(env); return r.receipt ?? (r.acilamadi ? null : Buffer.alloc(0)); } });
  const id = w.nodes.ayse.sendEmergency(RAPOR);
  assert.equal(w.nodes.ayse.carrying, 1, 'no ÇİM known yet: the authority only');
  const notice = merkez.announce(cimDuyuruMetni({ id: 'maras', enlem: 37.57, boylam: 36.92, yaricapKm: 3, pub: cimKey.pub, ad: 'Maraş' }), 30 * 86400000);
  w.nodes.ayse.receive(notice);
  w.nodes.kit.receive(notice); // a kit has it from its ÇİM's /v1/duyuru
  await w.run(1);
  assert.equal(w.nodes.ayse.carrying, 2, 'the ÇİM copy was made');
  assert.ok(w.nodes.ayse.imzaliZaman > 0, 'the signed issue time is kept as a lower bound on the clock');
  w.online.add('kit');
  await meet(w, [['ayse', 'kit']], 6);
  await settle();
  await meet(w, [['ayse', 'kit']], 4);
  assert.equal(cim.reports.length, 1, 'the offline ÇİM read the earlier call');
  assert.deepEqual(w.delivered.ayse, [id]);
  // a call outside every ÇİM area, or one already sealed to the ÇİM, gets no further copy
  w.nodes.ayse.sendEmergency({ ...RAPOR, konum: { enlem: 39.9, boylam: 32.8 } });
  const once = w.nodes.ayse.carrying;
  w.clock.t += 1000;
  w.nodes.ayse.receive(merkez.announce(cimDuyuruMetni({ id: 'maras', enlem: 37.57, boylam: 36.92, yaricapKm: 4, pub: cimKey.pub, ad: 'Maraş' }), 30 * 86400000));
  await w.run(1);
  assert.equal(w.nodes.ayse.carrying, once);
});

test('düğüm: a phone with internet uploads its call once; the ÇİM copy goes up only if the first is turned away', async () => {
  let w;
  const afad = createIdentity(), cimKey = createIdentity();
  const merkez = createAuthority({ identity: afad, ekKimlikler: () => [cimKey], now: () => w.clock.t });
  const cim = createAuthority({ identity: cimKey, now: () => w.clock.t });
  const yuklenen = [];
  let hedef = merkez;
  w = world(['ayse'], 0, 1, { authority: afad.pub,
    uplink: async (env) => { yuklenen.push(env.length); const r = hedef.al(env); return r.receipt ?? (r.acilamadi ? null : Buffer.alloc(0)); } });
  w.online.add('ayse');
  const id = w.nodes.ayse.sendEmergency(RAPOR, cimKey.pub);
  await w.run(3);
  await settle();
  assert.equal(yuklenen.length, 1, 'one envelope over the internet, not two');
  assert.deepEqual(w.delivered.ayse, [id]);
  // the phone's uplink is a ÇİM (a kit sending its own call): the authority's copy is kept there unopened, so the
  // ÇİM copy follows and the ÇİM reads it
  hedef = cim; yuklenen.length = 0;
  const id2 = w.nodes.ayse.sendEmergency(RAPOR, cimKey.pub);
  await w.run(3);
  await settle();
  await w.run(3);
  await settle();
  assert.equal(cim.reports.length, 1);
  assert.ok(w.delivered.ayse.includes(id2));
});
