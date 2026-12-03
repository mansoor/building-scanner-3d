// Builds the 3D viewer as one self-contained HTML file.
//
// The viewer in web/viewer is several files that load each other, which browsers only allow
// from a web server. This script packs the page, its styles and all of its code into a single
// file that works when opened straight from disk, with no server and no internet:
//
//     node tools/build-standalone-viewer.mjs [output.html]
//
// It needs Node 18 or newer and downloads the esbuild bundler through npx on first use.

import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ESBUILD = 'esbuild@0.28.2';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const viewer = join(root, 'web', 'viewer');
const output = resolve(process.argv[2] || 'building-scan-viewer.html');
const work = mkdtempSync(join(tmpdir(), 'viewer-'));
const bundle = join(work, 'viewer.bundle.js');

try {
  // The page names its libraries through an import map; tell the bundler the same thing.
  execFileSync('npx', [
    '--yes', ESBUILD,
    join(viewer, 'viewer.js'),
    '--bundle', '--format=esm', '--minify', '--legal-comments=none', '--log-level=warning',
    `--alias:three/addons=${join(viewer, 'lib', 'three', 'addons')}`,
    `--alias:three=${join(viewer, 'lib', 'three', 'three.module.js')}`,
    `--alias:fflate=${join(viewer, 'lib', 'fflate', 'browser.js')}`,
    `--outfile=${bundle}`,
  ], { stdio: 'inherit', shell: process.platform === 'win32' });

  const css = readFileSync(join(viewer, 'style.css'), 'utf8');
  // A closing script tag inside the code would end the inline script early.
  const js = readFileSync(bundle, 'utf8').replace(/<\/script/gi, '<\\/script');
  // The libraries' licences ask that their notices travel with every copy.
  const licences = [
    'This file includes the following libraries.',
    'three.js\n\n' + readFileSync(join(viewer, 'lib', 'three', 'LICENSE'), 'utf8').trim(),
    'fflate\n\n' + readFileSync(join(viewer, 'lib', 'fflate', 'LICENSE'), 'utf8').trim(),
  ].join('\n\n----\n\n').replace(/--+>/g, '');

  let html = readFileSync(join(viewer, 'index.html'), 'utf8');
  html = swap(html, /<link rel="stylesheet" href="style\.css">/, `<style>\n${css}</style>`);
  html = swap(html, /<script type="importmap">[\s\S]*?<\/script>\s*/, '');
  html = swap(html, /<script type="module" src="viewer\.js"><\/script>/, `<!--\n${licences}\n-->\n<script type="module">\n${js}\n</script>`);
  writeFileSync(output, html);
  console.log(`Wrote ${output} (${Math.round(html.length / 1024)} KB)`);
} finally {
  rmSync(work, { recursive: true, force: true });
}

/** Replaces the one place `pattern` matches, and fails loudly if the page no longer has it. */
function swap(text, pattern, replacement) {
  if (!pattern.test(text)) throw new Error(`web/viewer/index.html no longer contains ${pattern}`);
  return text.replace(pattern, () => replacement);
}
