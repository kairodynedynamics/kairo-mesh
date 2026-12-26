// Licence for a central server: who runs it, how many province panels (accounts limited to a set of
// provinces) it may open, until when. Signed by Kairodyne Dynamics' licence key; the authority's server checks the
// signature against the public halves below and refuses to open more panels than bought. Calls themselves never depend on a licence: an expired licence closes no
// emergency path, it only stops new panels from being opened.
//
// Text form: base64(JSON {kurum, panel, bitis: "YYYY-MM-DD", no}) + ";" + base64(Ed25519 signature)
import { createSigner, verifySignature } from './crypto.js';

const ONEK = Buffer.from('kairomesh-lisans-v1\n');
// Public halves of the licence keys (internal/anahtarlar/lisans). The test key is public (test/lisans-test) and is
// accepted only where a test passes it in.
export const LISANS_KOKLERI = ['dwTNQGcIl3JR5opFdr/NW31hOpsBmplAoTz1hFkv9y0='];

export function lisansYaz({ kurum, panel, bitis, no }, signer) {
  if (!kurum || !Number.isInteger(panel) || panel < 0 || !/^\d{4}-\d{2}-\d{2}$/.test(bitis)) throw new Error('lisans: kurum, panel (tam sayı), bitis (YYYY-AA-GG)');
  const govde = Buffer.from(JSON.stringify({ kurum, panel, bitis, no: no ?? Date.now().toString(36) })).toString('base64');
  return `${govde};${Buffer.from(signer.sign(Buffer.concat([ONEK, Buffer.from(govde)]))).toString('base64')}`;
}

// { kurum, panel, bitis, no, gecerli } for a well-signed licence (gecerli: not past its last day), else null.
export function lisansAc(metin, kokler = LISANS_KOKLERI, simdi = Date.now()) {
  const [govde, imza, fazla] = String(metin ?? '').trim().split(';');
  if (!govde || !imza || fazla !== undefined) return null;
  const sig = Buffer.from(imza, 'base64');
  const tamam = kokler.some((k) => verifySignature(Buffer.from(k, 'base64'), Buffer.concat([ONEK, Buffer.from(govde)]), sig));
  if (!tamam) return null;
  try {
    const l = JSON.parse(Buffer.from(govde, 'base64').toString('utf8'));
    return { ...l, gecerli: simdi < Date.parse(`${l.bitis}T23:59:59+03:00`) };
  } catch { return null; }
}

export const lisansImzaci = (gizli) => createSigner(gizli);
