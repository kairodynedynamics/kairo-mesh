// An append-only file of JSON lines that survives a power cut. A receipt makes every phone that carried the call drop
// its copy, so the server must not hand one out before the call is on the disk: callers append, then wait for
// `kalici()` (fsync) before they answer. Appends made while one fsync runs share the next one, so a flood of uploads
// costs a few fsyncs a second, not one per call.
import { openSync, closeSync, writeSync, readSync, fstatSync, ftruncateSync, fsyncSync, fsync, renameSync, writeFileSync, existsSync } from 'node:fs';

// Puts `gecici` in the place of `hedef`. On Windows a virus scanner or indexer that has the old file open for a moment
// makes the rename fail (EPERM); it is tried again for about a second instead of losing the write.
export function yerineKoy(gecici, hedef) {
  for (let i = 0; ; i++) {
    try { return renameSync(gecici, hedef); } catch (e) {
      if (i >= 20 || !['EPERM', 'EACCES', 'EBUSY'].includes(e.code)) throw e;
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 50);
    }
  }
}
// A small file replaced as a whole: a crash leaves the old one or the new one, never half of it.
export function dosyaYaz(yol, metin, secenek) { writeFileSync(yol + '.tmp', metin, secenek); yerineKoy(yol + '.tmp', yol); }

// Every record in the file, read in pieces (a file may outgrow the longest string). Unreadable lines are skipped.
function* oku(fd) {
  const parca = Buffer.allocUnsafe(1 << 22);
  let artik = Buffer.alloc(0), yer = 0;
  for (;;) {
    const n = readSync(fd, parca, 0, parca.length, yer);
    if (!n) break;
    yer += n;
    const b = Buffer.concat([artik, parca.subarray(0, n)]);
    let bas = 0;
    for (let i; (i = b.indexOf(10, bas)) >= 0; bas = i + 1) { const x = coz(b.subarray(bas, i)); if (x) yield x; }
    artik = Buffer.from(b.subarray(bas));
  }
  const x = coz(artik);
  if (x) yield x;
}
function coz(b) {
  if (!b.length) return null;
  try { const x = JSON.parse(b.toString('utf8')); return typeof x === 'object' ? x : null; } catch { return null; }
}

export function gunluk(yol) {
  const var_ = existsSync(yol);
  let fd = openSync(yol, var_ ? 'r+' : 'w+', 0o600), boy = fstatSync(fd).size;
  const kayitlar = [...oku(fd)];
  // a crash mid-write leaves a torn last line: end it, or the next record would be glued to it and lost on reload
  if (boy) {
    const son = Buffer.alloc(1);
    readSync(fd, son, 0, 1, boy - 1);
    if (son[0] !== 10) yaz('\n');
  }
  let kirli = false, suren = null, sira = null;

  function yaz(metin) {
    const b = Buffer.from(metin);
    try {
      for (let n = 0; n < b.length;) n += writeSync(fd, b, n, b.length - n, boy + n);
      boy += b.length;
    } catch (e) { // disk full: no half record stays behind, and the caller must not act as if it were stored
      try { ftruncateSync(fd, boy); } catch { /* ended by the next opening */ }
      throw e;
    }
  }
  const eszamanla = () => new Promise((ok, red) => fsync(fd, (e) => (e ? red(e) : ok())));

  return {
    kayitlar,
    // throws when the record could not be written
    ekle(x) { yaz(JSON.stringify(x) + '\n'); kirli = true; },
    // resolves once everything appended so far is on the disk
    kalici() {
      if (!kirli) return suren ?? Promise.resolve();
      if (suren) return (sira ??= suren.catch(() => {}).then(() => { sira = null; return this.kalici(); }));
      kirli = false;
      suren = eszamanla().then(() => { suren = null; }, (e) => { suren = null; kirli = true; throw e; });
      return suren;
    },
    // replaces the whole content: written beside the old file, on the disk before it takes its place
    yenidenYaz(liste) {
      const t = openSync(yol + '.tmp', 'w', 0o600);
      let n = 0;
      try {
        for (let i = 0; i < liste.length; i += 1000) {
          const b = Buffer.from(liste.slice(i, i + 1000).map((x) => JSON.stringify(x) + '\n').join(''));
          for (let k = 0; k < b.length;) k += writeSync(t, b, k);
          n += b.length;
        }
        fsyncSync(t);
      } finally { closeSync(t); }
      closeSync(fd); // Windows does not replace an open file
      try { yerineKoy(yol + '.tmp', yol); boy = n; kirli = false; } finally { fd = openSync(yol, 'r+'); boy = fstatSync(fd).size; }
    },
    kapat() { closeSync(fd); },
  };
}
