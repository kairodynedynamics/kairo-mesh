// One central authority, one dashboard per province: a regional panel sees only the calls in its provinces.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createAuthority, gatewayServer, bolgeGorunumu, ilBul, ilAdi, IL_ADLARI } from '../src/kurum.js';
import { createIdentity, createSigner } from '../src/crypto.js';

test('province lookup: 81 provinces, points and written names', () => {
  assert.equal(IL_ADLARI.length, 81);
  assert.equal(ilBul(36.2, 36.16), 'Hatay');
  assert.equal(ilBul(41.01, 28.97), 'İstanbul');
  assert.equal(ilBul(37.58, 36.93), 'Kahramanmaraş');
  assert.equal(ilBul(48.85, 2.35), null);
  assert.equal(ilAdi('kahramanmaras'), 'Kahramanmaraş');
  assert.equal(ilAdi('Hatay\'da'), null);
});

const kayit = (sender, report) => ({ sender, report, sentAt: 1, receivedAt: 1, sinyaller: [] });
const sahte = { reports: [
  kayit('a', { tur: 'enkaz', konum: { enlem: 36.2, boylam: 36.16 } }),        // Hatay by GPS
  kayit('a', { tur: 'konum', konum: { enlem: 36.21, boylam: 36.17 } }),       // its follow-up
  kayit('b', { tur: 'saglik', il: 'İstanbul' }),                              // İstanbul by the written province
  kayit('c', { tur: 'yangin' }),                                              // nowhere: central desk only
] };

test('a regional view keeps its province and the follow-ups of those calls', () => {
  assert.deepEqual(bolgeGorunumu(sahte, ['Hatay']).reports.map((e) => e.report.tur), ['enkaz', 'konum']);
  assert.deepEqual(bolgeGorunumu(sahte, ['istanbul', 'Hatay']).reports.length, 3);
  assert.equal(bolgeGorunumu(sahte, ['Van']).reports.length, 0);
});

test('regional keys open only their panel and cannot sign announcements', async () => {
  const server = gatewayServer(createAuthority({ identity: createIdentity(), signer: createSigner() }),
    { token: 'merkez-anahtari', paneller: [{ ad: 'Hatay', token: 'hatay-anahtari', iller: ['Hatay'] }] }).listen(0);
  const url = `http://127.0.0.1:${server.address().port}`;
  try {
    assert.equal((await fetch(`${url}/merkez/pano?t=hatay-anahtari`)).status, 200);
    assert.match(await (await fetch(`${url}/merkez/pano?t=hatay-anahtari`)).text(), /Hatay paneli/);
    assert.equal((await fetch(`${url}/merkez/pano?t=yanlis`)).status, 401);
    assert.equal((await fetch(`${url}/v1/duyuru`, { method: 'POST', body: 'x', headers: { authorization: 'Bearer hatay-anahtari' } })).status, 403);
    assert.equal((await fetch(`${url}/v1/duyuru`, { method: 'POST', body: 'Toplanma alanı: Atatürk Parkı', headers: { authorization: 'Bearer merkez-anahtari' } })).status, 200);
    assert.match(await (await fetch(`${url}/merkez/`)).text(), /action="\/merkez\/pano"/);
  } finally { server.close(); }
});

test('licence: signed, limited, expiring; only the central desk opens city panels', async () => {
  const { lisansYaz, lisansAc } = await import('../src/lisans.js');
  const { readFileSync } = await import('node:fs');
  const tk = JSON.parse(readFileSync(new URL('./lisans-test/lisans-anahtar.json', import.meta.url), 'utf8'));
  const imzaci = createSigner(Buffer.from(tk.gizli, 'base64'));
  const metin = lisansYaz({ kurum: 'Deneme Merkez', panel: 1, bitis: '2099-12-31' }, imzaci);
  assert.equal(lisansAc(metin, [tk.acik]).panel, 1);
  assert.equal(lisansAc(metin), null);                                   // the test key is not a production key
  assert.equal(lisansAc(metin.replace(/^./, 'x'), [tk.acik]), null);     // tampered
  assert.equal(lisansAc(lisansYaz({ kurum: 'x', panel: 1, bitis: '2020-01-01' }, imzaci), [tk.acik]).gecerli, false);

  const paneller = []; let kaydedilen = null;
  const server = gatewayServer(createAuthority({ identity: createIdentity(), signer: createSigner() }),
    { token: 'merkez', paneller, lisans: lisansAc(metin, [tk.acik]), panelKaydet: (l) => { kaydedilen = l; } }).listen(0);
  const url = `http://127.0.0.1:${server.address().port}`;
  const ac = (t, ad, iller) => fetch(`${url}/merkez/paneller?t=${t}`, { method: 'POST', body: new URLSearchParams({ ad, iller }) });
  try {
    const r = await ac('merkez', 'Hatay İl AFAD', 'hatay, Osmaniye');
    assert.equal(r.status, 200);
    const anahtar = (await r.text()).match(/<code>([A-Za-z0-9_-]+)<\/code>/)[1];
    assert.deepEqual(kaydedilen[0].iller, ['Hatay', 'Osmaniye']);
    assert.ok(!JSON.stringify(kaydedilen).includes(anahtar));               // only its hash is stored
    assert.match(await (await fetch(`${url}/merkez/pano?t=${anahtar}`)).text(), /Hatay İl AFAD paneli/);
    assert.equal((await fetch(`${url}/merkez/paneller?t=${anahtar}`)).status, 403);   // a city cannot open panels
    assert.equal((await ac('merkez', 'İzmir', 'İzmir')).status, 400);                  // licence allows one
  } finally { server.close(); }
});
