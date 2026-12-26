// The server's log: nothing acknowledged is lost to a crash, a torn line or a full disk.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync, appendFileSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { gunluk } from '../src/gunluk.js';
import { createAuthority } from '../src/kurum.js';
import { createIdentity, seal, addWork } from '../src/crypto.js';

const yeni = () => join(mkdtempSync(join(tmpdir(), 'gunluk-')), 'x.jsonl');

test('günlük: a torn last line does not swallow the next record', async () => {
  const yol = yeni();
  writeFileSync(yol, '{"a":1}\n{"a":2,"yar');
  const g = gunluk(yol);
  assert.deepEqual(g.kayitlar, [{ a: 1 }]);
  g.ekle({ a: 3 });
  await g.kalici();
  g.kapat();
  assert.deepEqual(gunluk(yol).kayitlar, [{ a: 1 }, { a: 3 }]);
});

test('günlük: appends during an fsync are covered by the next one; rewriting keeps the file usable', async () => {
  const yol = yeni(), g = gunluk(yol);
  for (let i = 0; i < 50; i++) g.ekle({ i });
  const ilk = g.kalici();
  for (let i = 50; i < 100; i++) g.ekle({ i });
  await Promise.all([ilk, g.kalici(), g.kalici()]);
  assert.equal(readFileSync(yol, 'utf8').trim().split('\n').length, 100);
  g.yenidenYaz([{ i: 'tek' }]);
  g.ekle({ i: 'sonra' });
  await g.kalici();
  assert.deepEqual(gunluk(yol).kayitlar, [{ i: 'tek' }, { i: 'sonra' }]);
});

test('günlük: records longer than one read piece, and Turkish letters on a piece boundary, come back whole', () => {
  const yol = yeni(), uzun = 'ğ'.repeat(3 << 20);
  writeFileSync(yol, JSON.stringify({ uzun }) + '\n');
  appendFileSync(yol, JSON.stringify({ son: 'ş' }) + '\n');
  const k = gunluk(yol).kayitlar;
  assert.equal(k[0].uzun, uzun);
  assert.equal(k[1].son, 'ş');
});

test('kurum: a call that could not be written gets no receipt, not even on the second try', () => {
  const yol = yeni(), id = createIdentity(), a = createAuthority({ identity: id, log: yol });
  const t = Buffer.alloc(8); t.writeBigUInt64BE(BigInt(Date.now()));
  const env = addWork(seal(createIdentity(), id.pub, Buffer.concat([Buffer.alloc(16, 5), t, Buffer.from('{"tur":"enkaz"}')])));
  a.kapat(); // stands in for a full disk: every write fails
  assert.throws(() => a.receive(env));
  assert.throws(() => a.receive(env), 'the call was not remembered as stored');
  assert.equal(a.reports.length, 0);
  assert.ok(createAuthority({ identity: id, log: yol }).receive(env), 'once the disk works again it is taken');
});
