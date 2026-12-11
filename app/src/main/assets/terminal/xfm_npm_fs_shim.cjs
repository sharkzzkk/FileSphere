'use strict';
// xfm-npm-fs-shim.cjs
// Contorna os defeitos de traducao de syscalls do PRoot (rename/link/stat/unlink)
// que quebram o cacache do npm dentro do Debian/PRoot.
//
// Carregado via NODE_OPTIONS=--require. Nao altera a semantica em filesystem
// saudavel: o shim so reage a erros transitorios (ENOENT/EACCES/EPERM/EBUSY)
// devolvidos pelo PRoot quando a operacao na verdade ja foi concluida.
//
// Por que os erros sao transitorios no PRoot:
//  - a extensao --link2symlink intercepta rename/unlink/stat e refaz, no
//    namespace do host, operacoes de rename/unlink/symlink sem serializar
//    entre threads; a corrupcao e convertida em -errno entregue ao guest.
//  - a traducao de caminho do PRoot pode reaproveitar um cache obsoleto.
//
// O link() e convertido em copia porque o --link2symlink cria symlinks
// pendentes; a copia e atomicamente publicada via rename.

const fs = require('fs');
const path = require('path');

const RENAME_RETRY_CODES = new Set(['ENOENT', 'EACCES', 'EPERM', 'EBUSY', 'EISDIR', 'ENOTEMPTY']);
const UNLINK_RETRY_CODES = new Set(['ENOENT', 'EACCES', 'EPERM', 'EBUSY']);
const STAT_RETRY_CODES = new Set(['ENOENT']);
const SYMLINK_RETRY_CODES = new Set(['EACCES', 'EPERM', 'ENOSYS', 'ENOTSUP', 'EOPNOTSUPP', 'EROFS', 'EINVAL']);
const SLEEP_MS = 25;
const RENAME_ATTEMPTS = 4;
const STAT_ATTEMPTS = 3;

let tmpCounter = 0;

function sleep(ms) {
  try {
    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
  } catch (e) { /* Sem espera: segue com retentativa imediata. */ }
}

// The originals are captured before the patch, so the recovery path never calls
// the patched function again (that would recurse forever).
const origRenameSync = fs.renameSync.bind(fs);
const origRename = fs.rename.bind(fs);
const origPromRename = fs.promises.rename.bind(fs.promises);
const origLinkSync = fs.linkSync.bind(fs);
const origLink = fs.link.bind(fs);
const origPromLink = fs.promises.link.bind(fs.promises);
const origSymlinkSync = fs.symlinkSync.bind(fs);
const origSymlink = fs.symlink.bind(fs);
const origPromSymlink = fs.promises.symlink.bind(fs.promises);
const origUnlinkSync = fs.unlinkSync.bind(fs);
const origUnlink = fs.unlink.bind(fs);
const origPromUnlink = fs.promises.unlink.bind(fs.promises);
const origStatSync = fs.statSync.bind(fs);
const origStat = fs.stat.bind(fs);
const origPromStat = fs.promises.stat.bind(fs.promises);
const origLstatSync = fs.lstatSync.bind(fs);
const origLstat = fs.lstat.bind(fs);
const origPromLstat = fs.promises.lstat.bind(fs.promises);

function lstatSafe(target) {
  try { return fs.lstatSync(target); } catch (e) { return null; }
}

// Requisicao de stat/rename so interessa dentro do cache do npm; fora dele o
// ENOENT e legitimo e nao deve ser atrasado.
function cacheRoot() {
  const root = process.env.XFM_NPM_CACHE_DIR;
  return root ? path.resolve(root) : '';
}

function insideCache(target) {
  if (typeof target !== 'string' || !target) return false;
  const root = cacheRoot();
  if (!root) return false;
  let resolved;
  try { resolved = path.resolve(target); } catch (e) { return false; }
  return resolved === root || resolved.startsWith(root + path.sep);
}

function existsWithRetry(target, attempts) {
  for (let i = 0; i <= attempts; i++) {
    const info = lstatSafe(target);
    if (info) return info;
    if (i < attempts) sleep(SLEEP_MS * (i + 1));
  }
  return null;
}

function errorWithCode(code, message) {
  const error = new Error(message || code);
  error.code = code;
  error.errno = -code;
  return error;
}

function mkdirFor(target) {
  try { fs.mkdirSync(path.dirname(target), { recursive: true }); } catch (e) { /* ja existe */ }
}

// Recupera um rename que o PRoot reportou como falha mesmo com a origem
// presente: repete, depois usa copia+unlink como ultimo recurso.
function recoverRename(src, dest, err) {
  if (!err || !RENAME_RETRY_CODES.has(err.code)) throw err;
  if (typeof src !== 'string' || typeof dest !== 'string') throw err;
  const info = existsWithRetry(src, STAT_ATTEMPTS);
  if (!info) throw err; // Origem realmente ausente: ENOENT legitimo.
  let last = err;
  for (let i = 0; i < RENAME_ATTEMPTS; i++) {
    mkdirFor(dest);
    try { return origRenameSync(src, dest); } catch (e) { last = e; }
    sleep(SLEEP_MS * (i + 1));
  }
  if (info.isFile()) {
    const tmp = dest + '.xfm-rename-' + process.pid + '-' + (tmpCounter++);
    try {
      fs.copyFileSync(src, tmp);
      try { origRenameSync(tmp, dest); }
      catch (e) { fs.copyFileSync(src, dest); }
      try { origUnlinkSync(tmp); } catch (e) { /* temporario ja publicado */ }
      try { origUnlinkSync(src); } catch (e) { /* origem ja consumida */ }
      return undefined;
    } catch (e) {
      try { origUnlinkSync(tmp); } catch (e2) { /* nada a fazer */ }
      last = e;
    }
  }
  throw last;
}

// link() vira copia atomica: o --link2symlink do PRoot produziria symlinks
// pendentes e o npm perderia o conteudo do blob.
function linkAsCopy(src, dest) {
  const info = lstatSafe(src);
  if (!info || !info.isFile()) return false;
  if (lstatSafe(dest)) throw errorWithCode('EEXIST', 'EEXIST: link target already exists');
  const tmp = dest + '.xfm-link-' + process.pid + '-' + (tmpCounter++);
  fs.copyFileSync(src, tmp);
  try { origRenameSync(tmp, dest); }
  catch (e) {
    try { origUnlinkSync(tmp); } catch (e2) { /* nada a fazer */ }
    throw e;
  }
  return true;
}

function recoverUnlink(target, err) {
  if (!err || !UNLINK_RETRY_CODES.has(err.code)) throw err;
  if (typeof target !== 'string') throw err;
  const info = existsWithRetry(target, STAT_ATTEMPTS);
  if (!info) throw err;
  let last = err;
  for (let i = 0; i < RENAME_ATTEMPTS; i++) {
    try { origUnlinkSync(target); return undefined; } catch (e) { last = e; }
    sleep(SLEEP_MS * (i + 1));
  }
  throw last;
}

function recoverStat(fail, target) {
  if (!fail || !STAT_RETRY_CODES.has(fail.code)) throw fail;
  if (!insideCache(target)) throw fail;
  const info = existsWithRetry(target, STAT_ATTEMPTS);
  if (!info) throw fail;
  try { return fail.retry(); } catch (e) { throw fail; }
}

fs.renameSync = function (a, b) {
  try { return origRenameSync(a, b); } catch (e) { return recoverRename(a, b, e); }
};

fs.rename = function (a, b, cb) {
  if (typeof cb !== 'function') return origRename(a, b, cb);
  origRename(a, b, function (err) {
    if (!err) return cb(null);
    let result = null;
    try { result = recoverRename(a, b, err); } catch (e) { return cb(e); }
    cb(null, result);
  });
};

fs.promises.rename = async function (a, b) {
  try { return await origPromRename(a, b); } catch (e) { return recoverRename(a, b, e); }
};

fs.linkSync = function (a, b) {
  try {
    if (linkAsCopy(a, b)) return undefined;
  } catch (e) {
    throw e;
  }
  return origLinkSync(a, b);
};

fs.link = function (a, b, cb) {
  if (typeof cb !== 'function') return origLink(a, b, cb);
  let copied = false;
  try { copied = linkAsCopy(a, b); } catch (e) { return cb(e); }
  if (copied) return cb(null);
  origLink(a, b, cb);
};

fs.promises.link = async function (a, b) {
  try {
    if (linkAsCopy(a, b)) return undefined;
  } catch (e) {
    throw e;
  }
  return origPromLink(a, b);
};

fs.unlinkSync = function (target) {
  try { return origUnlinkSync(target); } catch (e) { return recoverUnlink(target, e); }
};

fs.unlink = function (target, cb) {
  if (typeof cb !== 'function') return origUnlink(target, cb);
  origUnlink(target, function (err) {
    if (!err) return cb(null);
    try { recoverUnlink(target, err); } catch (e) { return cb(e); }
    cb(null);
  });
};

fs.promises.unlink = async function (target) {
  try { return await origPromUnlink(target); } catch (e) { return recoverUnlink(target, e); }
};

function copySymlinkAsFile(target, dest) {
  const rawTarget = target instanceof URL
    ? require('url').fileURLToPath(target)
    : Buffer.isBuffer(target) ? target.toString() : String(target);
  const destPath = dest instanceof URL
    ? require('url').fileURLToPath(dest)
    : Buffer.isBuffer(dest) ? dest.toString() : String(dest);
  const source = path.isAbsolute(rawTarget)
    ? rawTarget
    : path.resolve(path.dirname(destPath), rawTarget);
  let info;
  try { info = origStatSync(source); } catch (e) { return false; }
  if (!info || !info.isFile()) return false;
  if (lstatSafe(destPath)) return false;
  try {
    fs.copyFileSync(source, destPath);
  } catch (e) {
    try { origUnlinkSync(destPath); } catch (e2) { /* no partial copy */ }
    throw e;
  }
  return true;
}

function symlinkFallback(target, dest, type, originalError) {
  if (!originalError || !SYMLINK_RETRY_CODES.has(originalError.code)) throw originalError;
  if (copySymlinkAsFile(target, dest)) return undefined;
  throw originalError;
}

fs.symlinkSync = function (target, dest, type) {
  try { return origSymlinkSync(target, dest, type); }
  catch (e) { return symlinkFallback(target, dest, type, e); }
};

fs.symlink = function (target, dest, type, cb) {
  if (typeof type === 'function') { cb = type; type = undefined; }
  if (typeof cb !== 'function') return origSymlink(target, dest, type, cb);
  origSymlink(target, dest, type, function (err) {
    if (!err) return cb(null);
    try { symlinkFallback(target, dest, type, err); return cb(null); }
    catch (e) { return cb(e); }
  });
};

fs.promises.symlink = async function (target, dest, type) {
  try { return await origPromSymlink(target, dest, type); }
  catch (e) { return symlinkFallback(target, dest, type, e); }
};

function patchStatSync(name) {
  const original = name === 'lstatSync' ? origLstatSync : origStatSync;
  fs[name] = function (target, options) {
    try { return original(target, options); }
    catch (e) {
      if (e.code === 'ENOENT' && options && options.throwIfNoEntry === false) {
        // A transient PRoot error still gets retried when the target really exists.
        try { return recoverStat({ code: e.code, retry: function () { return original(target, options); } }, target); }
        catch (e2) { return undefined; }
      }
      return recoverStat({ code: e.code, retry: function () { return original(target, options); } }, target);
    }
  };
}

function patchStatCallback(name) {
  const original = name === 'lstat' ? origLstat : origStat;
  fs[name] = function (target, options, cb) {
    if (typeof options === 'function') { cb = options; options = undefined; }
    if (typeof cb !== 'function') return original(target, options, cb);
    original(target, options, function (err, stats) {
      if (!err) return cb(null, stats);
      if (err.code !== 'ENOENT' || !insideCache(target)) return cb(err);
      if (!existsWithRetry(target, STAT_ATTEMPTS)) return cb(err);
      original(target, options, function (retryErr, retryStats) {
        if (retryErr) return cb(err);
        cb(null, retryStats);
      });
    });
  };
}

function patchStatPromise(name) {
  const original = name === 'lstat' ? origPromLstat : origPromStat;
  fs.promises[name] = async function (target, options) {
    try { return await original(target, options); }
    catch (e) {
      if (e.code !== 'ENOENT' || !insideCache(target)) throw e;
      if (!existsWithRetry(target, STAT_ATTEMPTS)) throw e;
      try { return await original(target, options); } catch (e2) { throw e; }
    }
  };
}

patchStatSync('statSync');
patchStatSync('lstatSync');
patchStatCallback('stat');
patchStatCallback('lstat');
patchStatPromise('stat');
patchStatPromise('lstat');

if (typeof fs.rmSync === 'function') {
  const origRmSync = fs.rmSync.bind(fs);
  fs.rmSync = function (target, options) {
    try { return origRmSync(target, options); } catch (e) { return recoverUnlink(target, e); }
  };
}

if (typeof fs.rm === 'function') {
  const origRm = fs.rm.bind(fs);
  fs.rm = function (target, options, cb) {
    if (typeof options === 'function') { cb = options; options = undefined; }
    if (typeof cb !== 'function') return origRm(target, options, cb);
    origRm(target, options, function (err) {
      if (!err) return cb(null);
      try { recoverUnlink(target, err); } catch (e) { return cb(e); }
      cb(null);
    });
  };
}

if (fs.promises && typeof fs.promises.rm === 'function') {
  const origPromRm = fs.promises.rm.bind(fs.promises);
  fs.promises.rm = async function (target, options) {
    try { return await origPromRm(target, options); } catch (e) { return recoverUnlink(target, e); }
  };
}

// Node >= 12 expoe o mesmo objeto em 'fs/promises' e 'fs'.refs(). Promises;
// o patch acima ja cobre os dois, mas a checagem evita divergencia caso o
// objeto seja distinto em alguma versao.
try {
  const fsp = require('fs/promises');
  if (fsp && fsp !== fs.promises && typeof fsp.rename === 'function') {
    // Objeto distinto: reaproveita as mesmas funcoes de recuperacao.
    fsp.rename = fs.promises.rename;
    fsp.link = fs.promises.link;
    fsp.symlink = fs.promises.symlink;
    fsp.unlink = fs.promises.unlink;
    fsp.stat = fs.promises.stat;
    fsp.lstat = fs.promises.lstat;
  }
} catch (e) { /* fs/promises indisponivel: nada a fazer. */ }
