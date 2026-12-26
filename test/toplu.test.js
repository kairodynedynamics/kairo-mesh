// Batched uploads (gateway kits on satellite links) and kit codes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { createIdentity, createSigner, seal, addWork, sha256 } from '../src/crypto.js';
import { createAuthority, gatewayServer, topluKodla, topluCoz, topluYanit, topluYanitCoz, httpUplinkToplu,
  kitKoduImzala, kitKoduAc } from '../src/kurum.js';

function zarf(kurumPub, rapor, gonderen = createIdentity()) {
  const receipt = randomBytes(16), t = Buffer.alloc(8);
  t.writeBigUInt64BE(BigInt(Date.now()));
  const env = addWork(seal(gonderen, kurumPub, Buffer.concat([receipt, t, Buffer.from(JSON.stringify(rapor))])));
  return { env, receipt };
}
const RAPOR = { v: 1, tur: 'enkaz', aciliyet: 1, kisi: 2, konum: { enlem: 37.5753, boylam: 36.9228, dogruluk_m: 9 } };

test('toplu: codec round trip, and malformed bodies are refused', () => {
  const a = [Buffer.from('bir'), Buffer.alloc(3000, 7), Buffer.from([1])];
  assert.deepEqual(topluCoz(topluKodla(a)).map((b) => Buffer.from(b)), a);
  assert.throws(() => topluCoz(Buffer.from([0, 0, 0, 9, 1])));
  assert.throws(() => topluCoz(Buffer.from([0, 0])));
  const r = randomBytes(16);
  assert.deepEqual(topluYanitCoz(topluYanit([r, null]), 2), [r, Buffer.alloc(0)]);
});

test('toplu: the server takes many envelopes in one request; receipts match, junk is refused, duplicates count once', async () => {
  const kurum = createAuthority({ identity: createIdentity() });
  const server = gatewayServer(kurum).listen(0);
  await new Promise((ok) => server.once('listening', ok));
  try {
    const zarflar = Array.from({ length: 40 }, (_, i) => zarf(kurum.pub, { ...RAPOR, kisi: i % 5 }));
    const res = await fetch(`http://127.0.0.1:${server.address().port}/v1/acil/toplu`, { method: 'POST',
      body: topluKodla([...zarflar.map((z) => z.env), randomBytes(300), zarflar[0].env]) });
    assert.equal(res.status, 200);
    const sonuc = topluYanitCoz(Buffer.from(await res.arrayBuffer()), 42);
    zarflar.forEach((z, i) => assert.ok(sonuc[i].equals(z.receipt)));
    assert.equal(sonuc[40].length, 0);          // junk: refused for good
    assert.ok(sonuc[41].equals(zarflar[0].receipt)); // the same envelope again: same receipt
    assert.equal(kurum.reports.length, 40);
  } finally { server.close(); }
});

test('toplu: httpUplinkToplu coalesces calls into one request and falls back to single posts on an old server', async () => {
  const kurum = createAuthority({ identity: createIdentity() });
  let toplu = 0;
  const server = gatewayServer(kurum).listen(0);
  server.prependListener('request', (req) => { if (req.url.endsWith('/toplu')) toplu++; });
  await new Promise((ok) => server.once('listening', ok));
  try {
    const up = httpUplinkToplu(`http://127.0.0.1:${server.address().port}/v1/acil`, { bekleMs: 30 });
    const zarflar = Array.from({ length: 25 }, () => zarf(kurum.pub, RAPOR));
    const makbuz = await Promise.all(zarflar.map((z) => up(z.env)));
    zarflar.forEach((z, i) => assert.ok(makbuz[i].equals(z.receipt)));
    assert.equal(toplu, 1);
    assert.equal((await up(randomBytes(200))).length, 0);
  } finally { server.close(); }
  // a server that predates the batch endpoint
  const { createServer } = await import('node:http');
  const eski = createServer((req, res) => {
    if (req.url === '/v1/acil') { const p = []; req.on('data', (c) => p.push(c)); req.on('end', () => {
      const r = kurum.receive(Buffer.concat(p)); r ? res.end(r) : res.writeHead(422).end(); }); }
    else res.writeHead(404).end();
  }).listen(0);
  await new Promise((ok) => eski.once('listening', ok));
  try {
    const up = httpUplinkToplu(`http://127.0.0.1:${eski.address().port}/v1/acil`, { bekleMs: 10 });
    const z = zarf(kurum.pub, RAPOR);
    assert.ok((await up(z.env)).equals(z.receipt));
    const z2 = zarf(kurum.pub, RAPOR);
    assert.ok((await up(z2.env)).equals(z2.receipt));
  } finally { eski.close(); }
  // no server at all: null (retry later), never a crash
  const up = httpUplinkToplu('http://127.0.0.1:9/v1/acil', { bekleMs: 5 });
  assert.equal(await up(zarf(kurum.pub, RAPOR).env), null);
});

// (süre, iptal ve alan değişiklikleri: test/cim-anahtar.test.js)
test('kit kodu: only the authority signs a kit; altered or foreign codes are refused', () => {
  const imza = createSigner(), baska = createSigner(), bitis = Date.now() + 86400000;
  const k = { id: '0123456789ab', ad: 'Kahramanmaraş Stadyum ÇİM-1 kiti', adres: 'http://192.168.50.10:8090/', cim: 'maras-1', bitis };
  const kod = kitKoduImzala(k, imza);
  assert.deepEqual(kitKoduAc(kod, imza.pub), { ...k, adres: 'http://192.168.50.10:8090' });
  assert.equal(kitKoduAc(kod, baska.pub), null);
  assert.equal(kitKoduAc(kod.replace('192.168.50.10', '10.0.0.66'), imza.pub), null);
  assert.deepEqual(kitKoduAc(kitKoduImzala({ ...k, adres: '' }, imza), imza.pub), { ...k, adres: '' });
  assert.equal(sha256(Buffer.from(kod)).length, 32);
});
