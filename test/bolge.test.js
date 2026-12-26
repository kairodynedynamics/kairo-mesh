// Province lookup (a call's province from its GPS or from the written name) and the licence for province panels.
import test from 'node:test';
import assert from 'node:assert/strict';
import { ilBul, ilAdi, IL_ADLARI } from '../src/kurum.js';
import { createSigner } from '../src/crypto.js';

test('province lookup: 81 provinces, points and written names', () => {
  assert.equal(IL_ADLARI.length, 81);
  assert.equal(ilBul(36.2, 36.16), 'Hatay');
  assert.equal(ilBul(41.01, 28.97), 'İstanbul');
  assert.equal(ilBul(37.58, 36.93), 'Kahramanmaraş');
  assert.equal(ilBul(48.85, 2.35), null);
  assert.equal(ilAdi('kahramanmaras'), 'Kahramanmaraş');
  assert.equal(ilAdi('Hatay\'da'), null);
});

test('licence: signed, expiring, and the test key opens nothing in production', async () => {
  const { lisansYaz, lisansAc } = await import('../src/lisans.js');
  const { readFileSync } = await import('node:fs');
  const tk = JSON.parse(readFileSync(new URL('./lisans-test/lisans-anahtar.json', import.meta.url), 'utf8'));
  const imzaci = createSigner(Buffer.from(tk.gizli, 'base64'));
  const metin = lisansYaz({ kurum: 'Deneme Merkez', panel: 1, bitis: '2099-12-31' }, imzaci);
  assert.equal(lisansAc(metin, [tk.acik]).panel, 1);
  assert.equal(lisansAc(metin), null);                                   // the test key is not a production key
  assert.equal(lisansAc(metin.replace(/^./, 'x'), [tk.acik]), null);     // tampered
  assert.equal(lisansAc(lisansYaz({ kurum: 'x', panel: 1, bitis: '2020-01-01' }, imzaci), [tk.acik]).gecerli, false);
});
