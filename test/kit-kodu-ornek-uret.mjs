// test/kit-kodu-ornek.json'u üretir: Kotlin KitKoduTest aynı kodları kabul ve reddetmeli. Anahtar yalnız bu test içindir.
//   node test/kit-kodu-ornek-uret.mjs
import { writeFileSync } from 'node:fs';
import { createSigner } from '../src/crypto.js';
import { kitKoduImzala } from '../src/kurum.js';

const imza = createSigner(Buffer.alloc(32, 7)), baska = createSigner(Buffer.alloc(32, 9));
const UZAK = 4102444800000; // 2100-01-01: geçerli örnekler testler sürdükçe geçerli kalsın
const a = { id: '0123456789ab', ad: 'Kahramanmaraş Stadyum ÇİM-1 kiti', adres: 'http://192.168.50.10:8090', cim: 'maras-1', bitis: UZAK };
const b = { id: 'fedcba987654', ad: 'Gezici araç 3', adres: '', cim: 'hatay-2', bitis: UZAK };
const ka = kitKoduImzala(a, imza), kb = kitKoduImzala(b, imza);
writeFileSync(new URL('./kit-kodu-ornek.json', import.meta.url), JSON.stringify({
  not: 'Kit kodu doğrulama örnekleri (YALNIZ TEST; node test/kit-kodu-ornek-uret.mjs). Kotlin aynılarını kabul ve reddetmeli.',
  imzaAcik: imza.pub.toString('base64'),
  gecerli: { [ka]: a, [kb]: b },
  gecersiz: {
    sahteAdres: ka.replace('192.168.50.10', '10.0.0.66'),
    sahteAd: ka.replace('ÇİM-1', 'ÇİM-2'),
    sahteKimlik: ka.replace('0123456789ab', '0123456789ac'),
    sahteCim: ka.replace('maras-1', 'maras-2'),
    uzatilmis: kb.replace(String(UZAK), String(UZAK + 86400000)),
    suresiDolmus: kitKoduImzala({ ...a, bitis: 1_000_000_000_000 }, imza),
    eksik: ka.split(';').slice(0, 6).join(';'),
    baskaImza: kitKoduImzala(a, baska),
    eskiBicim: 'KAIROKIT1;Kahramanmaraş Stadyum ÇİM-1;http://192.168.50.10:8090;o+ZjIJyhqoxkKPJRgqfNC8sVlC2fOhCnX1NfLwFUcrKsklwYFD+W2vXYD80Q0qMM4/4bjTDrbNFotppEBGuGAw==',
    bos: '',
  },
}, null, 1) + '\n');
console.log('yazıldı: test/kit-kodu-ornek.json');
