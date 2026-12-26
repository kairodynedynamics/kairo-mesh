import test from 'node:test';
import assert from 'node:assert/strict';
import { hata } from '../site/netlify/edge-functions/basin-form.js';

const tam = { 'form-name': 'basin', Talep: 'Diğer', 'Ad soyad': 'Ayşe', 'Kurum veya ekip': 'X', email: 'a.b+c@ornek.com.tr', Mesaj: 'm' };
const dene = (degisen, alir = async () => true) => hata(new URLSearchParams({ ...tam, ...degisen }), alir);

test('press form: only a complete form with an address that can receive mail passes', async () => {
  assert.equal(await dene({}), null);
  for (const email of ['', 'a', 'a@b', 'a b@c.com', 'a@-c.com', 'a@c.com\nbcc:x@y.com', 'a@YOPMAIL.com']) assert.ok(await dene({ email }), email);
  assert.match(await dene({}, async () => false), /e-posta almıyor/);
  assert.ok(await dene({ Mesaj: '  ' }));
  assert.ok(await dene({ Mesaj: 'x'.repeat(5001) }));
  assert.ok(await dene({ 'form-name': 'baska' }));
});
