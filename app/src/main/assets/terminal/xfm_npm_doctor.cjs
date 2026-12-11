'use strict';
// xfm-npm-doctor.cjs
// Diagnostico do filesystem do PRoot usado pelo npm dentro do Debian.
//
// Testa, no diretorio do cache do npm, o comportamento de rename, link,
// mkdir, stat e unlink sob concorrencia. O PRoot pode responder ENOENT
// para operacoes que ja foram concluidas (traducao de syscall +
// extensao --link2symlink), o que quebra o cacache do npm.
//
// Uso (dentro do terminal Debian):
//   xfm-npm-doctor
//
// Saida: relatorio por teste e veredito final (OK / DEGRADED / BROKEN).

const fs = require('fs');
const os = require('os');
const path = require('path');

const HOME = process.env.HOME || os.homedir() || '/root';
const CACHE = process.env.XFM_NPM_CACHE_DIR || path.join(HOME, '.cache', 'xfm-npm');
const ROOT = process.env.XFM_NPM_DOCTOR_DIR || path.join(CACHE, '_doctor');
const ITER = Math.max(4, Number(process.env.XFM_NPM_DOCTOR_ITERATIONS || 24));
const WIDE = Math.max(2, Number(process.env.XFM_NPM_DOCTOR_WORKERS || 8));

const tests = [];

function record(name, failures, total, detail) {
  tests.push({ name: name, failures: failures, total: total, detail: detail || '' });
}

function report() {
  console.log('');
  console.log('=== xfm-npm-doctor: filesystem do PRoot para o npm ===');
  console.log('cache do npm : ' + CACHE);
  console.log('area de teste: ' + ROOT);
  console.log('iteracoes    : ' + ITER + ' por teste, ' + WIDE + ' operacoes em paralelo');
  console.log('');
  let failed = 0;
  for (const test of tests) {
    const status = test.failures === 0 ? '[ OK ]' : '[FALHA]';
    console.log(status + ' ' + test.name + ' (' + (test.total - test.failures) + '/' + test.total + ')'
      + (test.detail ? ' - ' + test.detail : ''));
    if (test.failures !== 0) failed++;
  }
  console.log('');
  console.log('--- ambiente ---');
  console.log('kernel          : ' + os.release() + ' (' + os.arch() + ')');
  console.log('node            : ' + process.version);
  console.log('PROOT_LOADER    : ' + (process.env.PROOT_LOADER ? 'presente (PRoot ativo)' : 'ausente'));
  console.log('PROOT_TMP_DIR   : ' + (process.env.PROOT_TMP_DIR || '(padrao)'));
  console.log('PROOT_NO_SECCOMP: ' + (process.env.PROOT_NO_SECCOMP || '(nao definido)'));
  console.log('link2symlink    : ' + (link2symlinkActive ? 'ATIVO (hardlinks viram symlinks)' : 'inativo (hardlinks reais)'));
  console.log('ponto de montagem do cache: ' + mountPointFor(CACHE));
  console.log('');
  if (failed === 0) {
    console.log('VEREDITO: OK - rename/link/stat/unlink estao consistentes neste diretorio.');
    if (link2symlinkActive) {
      console.log('Aviso: o PRoot esta com --link2symlink ativo. Em caches concorrentes isso');
      console.log('       pode produzir ENOENT. Considere: xfm-proot-config link2symlink off');
    }
    console.log('');
    return 0;
  }
  console.log('VEREDITO: ' + (failed <= 2 ? 'DEGRADED' : 'BROKEN')
    + ' - ' + failed + ' de ' + tests.length + ' testes falharam neste diretorio.');
  console.log('');
  console.log('Causas provaveis:');
  console.log('  1. PRoot com --link2symlink: use xfm-proot-config link2symlink off e reinicie o terminal.');
  console.log('  2. Cache em armazenamento Android (sdcardfs/FUSE): mova o cache para o rootfs.');
  console.log('  3. Bug do PRoot: a correcao nativa esta em third_party/proot-android/patches/.');
  console.log('');
  return failed <= 2 ? 1 : 2;
}

let link2symlinkActive = false;

function mountPointFor(target) {
  try {
    const mounts = fs.readFileSync('/proc/mounts', 'utf8');
    const wanted = path.resolve(target);
    let best = 'desconhecido';
    let bestLength = -1;
    for (const line of mounts.split('\n')) {
      if (!line) continue;
      const parts = line.split(/\s+/);
      if (parts.length < 3) continue;
      const raw = parts[1];
      const point = raw.endsWith('/') ? raw.slice(0, -1) : raw;
      if ((wanted === point || wanted.startsWith(point + '/')) && point.length > bestLength) {
        best = raw + ' (' + parts[2] + ')';
        bestLength = point.length;
      }
    }
    return best;
  } catch (e) {
    return 'indisponivel';
  }
}

function cleanRoot() {
  try { fs.rmSync(ROOT, { recursive: true, force: true }); } catch (e) { /* ignora */ }
  fs.mkdirSync(path.join(ROOT, 'tmp'), { recursive: true });
  fs.mkdirSync(path.join(ROOT, 'final'), { recursive: true });
}

async function testRenameSequential() {
  let failures = 0;
  const total = ITER;
  for (let i = 0; i < total; i++) {
    const src = path.join(ROOT, 'tmp', 'seq-' + i);
    const dest = path.join(ROOT, 'final', 'seq-' + i);
    try {
      fs.writeFileSync(src, 'payload-' + i);
      fs.renameSync(src, dest);
      if (!fs.existsSync(dest)) failures++;
    } catch (e) {
      failures++;
    }
  }
  record('rename sequencial', failures, total, failures ? 'erro de rename com origem presente' : '');
}

async function testRenameParallel() {
  const total = WIDE * ITER;
  let failures = 0;
  const jobs = [];
  for (let w = 0; w < WIDE; w++) {
    for (let i = 0; i < ITER; i++) {
      const index = w + '-' + i;
      const src = path.join(ROOT, 'tmp', 'par-' + index);
      const dest = path.join(ROOT, 'final', 'par-' + index);
      jobs.push((async () => {
        try {
          await fs.promises.writeFile(src, 'payload-' + index);
          await fs.promises.rename(src, dest);
          const info = await fs.promises.stat(dest);
          if (info.size !== ('payload-' + index).length) failures++;
        } catch (e) {
          failures++;
        }
      })());
    }
  }
  await Promise.all(jobs);
  record('rename paralelo (cacache)', failures, total, failures ? 'ENOENT/erro sob concorrencia' : '');
}

async function testLinkSemantics() {
  const total = 1;
  let failures = 0;
  const src = path.join(ROOT, 'tmp', 'link-src');
  const dest = path.join(ROOT, 'tmp', 'link-dest');
  try {
    fs.writeFileSync(src, 'link-payload');
    fs.linkSync(src, dest);
    const info = fs.lstatSync(dest);
    if (info.isSymbolicLink()) {
      link2symlinkActive = true;
      let target = '';
      try { target = fs.readlinkSync(dest); } catch (e) { target = '(ilegivel)'; }
      record('semantica de link', 0, total, 'symlink detectado -> --link2symlink ativo (' + target + ')');
      return;
    }
    const srcInfo = fs.lstatSync(src);
    if (!srcInfo.isFile()) failures++;
    record('semantica de link', failures, total, 'hardlink real (nlink=' + srcInfo.nlink + ')');
  } catch (e) {
    link2symlinkActive = false;
    record('semantica de link', 1, total, 'link() falhou: ' + e.code);
  }
}

async function testLinkParallel() {
  const total = WIDE * ITER;
  let failures = 0;
  const jobs = [];
  for (let w = 0; w < WIDE; w++) {
    for (let i = 0; i < ITER; i++) {
      const index = w + '-' + i;
      const src = path.join(ROOT, 'tmp', 'lsrc-' + index);
      const dest = path.join(ROOT, 'tmp', 'ldest-' + index);
      jobs.push((async () => {
        try {
          await fs.promises.writeFile(src, 'link-' + index);
          await fs.promises.link(src, dest);
          await fs.promises.stat(dest);
        } catch (e) {
          failures++;
        }
      })());
    }
  }
  await Promise.all(jobs);
  record('link paralelo', failures, total, failures ? 'erro ao criar links' : '');
}

async function testMkdirParallel() {
  const total = WIDE * ITER;
  let failures = 0;
  const jobs = [];
  for (let w = 0; w < WIDE; w++) {
    for (let i = 0; i < ITER; i++) {
      const dir = path.join(ROOT, 'final', 'dir-' + w + '-' + i, 'deep', 'deeper');
      jobs.push((async () => {
        try {
          await fs.promises.mkdir(dir, { recursive: true });
          await fs.promises.stat(dir);
        } catch (e) {
          failures++;
        }
      })());
    }
  }
  await Promise.all(jobs);
  record('mkdir -p paralelo', failures, total, failures ? 'erro ao criar diretorios' : '');
}

async function testStatAfterWrite() {
  const total = WIDE * ITER;
  let failures = 0;
  const jobs = [];
  for (let w = 0; w < WIDE; w++) {
    for (let i = 0; i < ITER; i++) {
      const target = path.join(ROOT, 'final', 'stat-' + w + '-' + i);
      const payload = 'x'.repeat(64 + i);
      jobs.push((async () => {
        try {
          await fs.promises.writeFile(target, payload);
          const info = await fs.promises.stat(target);
          if (info.size !== payload.length) failures++;
        } catch (e) {
          failures++;
        }
      })());
    }
  }
  await Promise.all(jobs);
  record('stat logo apos write', failures, total, failures ? 'stat sem arquivo ou tamanho errado' : '');
}

async function testUnlinkParallel() {
  const total = WIDE * ITER;
  let failures = 0;
  const jobs = [];
  for (let w = 0; w < WIDE; w++) {
    for (let i = 0; i < ITER; i++) {
      const target = path.join(ROOT, 'final', 'unlink-' + w + '-' + i);
      jobs.push((async () => {
        try {
          await fs.promises.writeFile(target, 'x');
          await fs.promises.unlink(target);
          await fs.promises.stat(target).then(() => { failures++; }, () => {});
        } catch (e) {
          failures++;
        }
      })());
    }
  }
  await Promise.all(jobs);
  record('unlink paralelo', failures, total, failures ? 'erro ao remover arquivos' : '');
}

function testDanglingLinks() {
  let dangling = 0;
  let total = 0;
  const stack = [ROOT];
  while (stack.length) {
    const current = stack.pop();
    let entries = [];
    try { entries = fs.readdirSync(current, { withFileTypes: true }); } catch (e) { continue; }
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isDirectory()) { stack.push(full); continue; }
      total++;
      let info = null;
      try { info = fs.lstatSync(full); } catch (e) { continue; }
      if (!info.isSymbolicLink()) continue;
      try { fs.statSync(full); } catch (e) { dangling++; }
    }
  }
  record('symlinks pendentes', dangling, Math.max(total, 1), dangling ? 'links quebrados no cache' : '');
}

async function main() {
  cleanRoot();
  await testRenameSequential();
  await testRenameParallel();
  await testLinkSemantics();
  await testLinkParallel();
  await testMkdirParallel();
  await testStatAfterWrite();
  await testUnlinkParallel();
  testDanglingLinks();
  const code = report();
  try { fs.rmSync(ROOT, { recursive: true, force: true }); } catch (e) { /* ignora */ }
  process.exitCode = code;
}

main().catch((error) => {
  console.log('[FALHA] xfm-npm-doctor quebrou: ' + (error && error.stack ? error.stack : error));
  process.exitCode = 2;
});
