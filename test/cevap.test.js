// The way back: the authority's sealed answer reaches a caller without signal, and its receipt reaches the authority.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createIdentity, createSigner } from '../src/crypto.js';
import { createAuthority, cevapYap, cevapPaketi, cevapSorguCoz, zarfKimligi, makbuzOzeti, cimDuyuruMetni } from '../src/kurum.js';
import { world } from './world.js';

const settle = () => new Promise((res) => setTimeout(res, 20));

// a server that answers every call once, and remembers which answers came back read
function kur(names, { cevaplayan = null } = {}) {
  const imza = createSigner(), kimlik = createIdentity(), gelen = [], sorgular = [], okunan = [];
  let w;
  const kurum = createAuthority({ identity: kimlik, signer: imza, now: () => w.clock.t });
  const cagriOf = new Map(), cevap = new Map();
  w = world(names, 0, 1, { yabanci: true, authority: kurum.pub, authoritySign: imza.pub, onKurum: (n, c) => gelen.push([n, c]),
    uplink: async (env) => { const r = kurum.receive(env); if (r) cagriOf.set(zarfKimligi(env, makbuzOzeti(r)), { g: kurum.reports[0].sender, r }); return r; },
    cevapHatti: async (b) => {
      const s = cevapSorguCoz(b), out = [];
      sorgular.push(s);
      for (const { id, makbuz } of s) {
        if (makbuz) { if ([...cevap.values()].some((c) => c.id === id && c.rh.equals(makbuzOzeti(makbuz)))) okunan.push(id); continue; }
        const g = cagriOf.get(id)?.g;
        if (!g) continue;
        const pub = Buffer.from(g, 'hex');
        if (!cevap.has(g)) cevap.set(g, cevapYap(cevaplayan ?? kimlik, pub, { ses: true, durum: 'yolda', metin: 'Ekip yola çıktı; sesi duyun', cagriMakbuzu: cagriOf.get(id).r }, w.clock.t));
        out.push(cevapPaketi(cevap.get(g), pub, w.clock.t));
      }
      return out;
    } });
  return { w, kurum, gelen, sorgular, okunan, cevap };
}
const bulus = async (w, a, b, n = 4) => { w.link(a, b); await w.run(n); await settle(); await w.run(2); w.link(a, b, false); };

test('cevap: a courier with internet brings the answer back to a caller without signal, and the authority learns it was read', async () => {
  const { w, kurum, gelen, okunan } = kur(['ayse', 'kurye', 'yabanci']);
  const cagri = w.nodes.ayse.sendEmergency({ v: 1, tur: 'enkaz' });
  await bulus(w, 'ayse', 'kurye');
  w.online.add('kurye');
  await w.run(3); await settle();
  assert.equal(kurum.reports.length, 1);
  w.clock.t += 6 * 60000; // the next time couriers ask for answers
  await w.run(2); await settle();
  w.online.delete('kurye');
  await bulus(w, 'kurye', 'yabanci'); // a stranger carries it on and cannot read it
  assert.equal(gelen.length, 0);
  await bulus(w, 'yabanci', 'ayse');
  assert.deepEqual(gelen, [['ayse', { cagri, ses: true, durum: 'yolda', metin: 'Ekip yola çıktı; sesi duyun', zaman: gelen[0][1].zaman }]]);
  await bulus(w, 'yabanci', 'kurye'); // the receipt travels back, and is reported at the next signal
  w.online.add('kurye');
  w.clock.t += 6 * 60000;
  await w.run(2); await settle();
  assert.equal(okunan.length, 1);
  await bulus(w, 'kurye', 'ayse');
  assert.equal(gelen.length, 1, 'shown once');
});

test('cevap: the caller\'s own phone asks when it has internet, and stops asking after three days', async () => {
  const { w, gelen, okunan, sorgular } = kur(['ayse']);
  w.online.add('ayse');
  w.nodes.ayse.sendEmergency({ v: 1, tur: 'barinma' });
  for (let i = 0; i < 4; i++) { w.clock.t += 61000; await w.run(1); await settle(); }
  assert.equal(gelen.length, 1);
  assert.equal(okunan.length, 1);
  w.clock.t += 3 * 86400000 + 61000;
  await w.run(1); await settle();
  const n = sorgular.length;
  w.clock.t += 600000; await w.run(1); await settle();
  assert.equal(sorgular.length, n);
});

test('cevap: an answer is accepted only from the authority or a ÇİM it announced; one that comes first waits for the notice', async () => {
  const cim = createIdentity(), { w, kurum, gelen } = kur(['ayse', 'kit'], { cevaplayan: cim });
  w.nodes.ayse.sendEmergency({ v: 1, tur: 'enkaz' });
  await bulus(w, 'ayse', 'kit');
  const pub = w.nodes.ayse.pub, c = cevapYap(cim, pub, { metin: 'geliyoruz' }, w.clock.t);
  w.nodes.kit.cevapAl(cevapPaketi(c, pub, w.clock.t)); // as a field kit gets it from its ÇİM
  const kitte = w.nodes.kit.carrying;
  await bulus(w, 'kit', 'ayse');
  assert.equal(gelen.length, 0, 'unknown key: not shown');
  assert.equal(w.nodes.kit.carrying, kitte, 'and the kit keeps it');
  w.nodes.kit.receive(kurum.announce(cimDuyuruMetni({ id: 'cim-1', enlem: 37, boylam: 37, yaricapKm: 3, pub: cim.pub, ad: 'Deneme' }), 86400000));
  await bulus(w, 'kit', 'ayse', 40);
  assert.deepEqual(gelen.map(([n, x]) => [n, x.metin, x.cagri]), [['ayse', 'geliyoruz', '']], 'an answer to no known call says so');
  // a stranger who knows the caller's key cannot speak as the authority
  const sahte = cevapYap(createIdentity(), pub, { ses: true, metin: 'dışarı çıkın' }, w.clock.t);
  w.nodes.kit.cevapAl(cevapPaketi(sahte, pub, w.clock.t));
  await bulus(w, 'kit', 'ayse');
  assert.equal(gelen.length, 1);
});

test('cevap: malformed queries and bundles are refused', () => {
  for (const b of [Buffer.alloc(0), Buffer.alloc(23), Buffer.alloc(24 * 257)]) assert.throws(() => cevapSorguCoz(b));
  const { w } = kur(['ayse']);
  for (const b of [Buffer.alloc(0), Buffer.alloc(40), Buffer.alloc(400, 1), Buffer.alloc(200000)]) w.nodes.ayse.cevapAl(b);
  assert.ok(w.nodes.ayse.carrying <= 1);
});
