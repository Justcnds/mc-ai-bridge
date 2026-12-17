#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { spawnSync } = require('child_process');
const { DEFAULT_RUN_DIR, parseArgs, dispatch } = require('./bridge-client');

const WORKSHOP_ROOT = path.resolve(__dirname, '..', '.agents', 'skills', 'minecraft-building-workshop');
const TOOLKIT_DIR = path.join(WORKSHOP_ROOT, 'toolkit');
const TOOLKIT_LIBS = [
  'lib/core.js',
  'lib/ring.js',
  'lib/hall.js',
  'lib/furniture.js',
  'lib/rooms.js',
  'lib/program.js',
  'lib/furniture-meta.js',
  'lib/decor.js',
  'lib/windowfix.js',
];

const FACINGS = ['north', 'east', 'south', 'west'];
const MIRROR_X_FACE = { east: 'west', west: 'east', north: 'north', south: 'south' };
const MIRROR_Z_FACE = { north: 'south', south: 'north', east: 'east', west: 'west' };

function transformBlockProps(block, transformFn) {
  if (typeof block !== 'string') return block;
  const idx = block.indexOf('[');
  if (idx < 0 || !block.endsWith(']')) return block;
  const id = block.slice(0, idx);
  const rawProps = block.slice(idx + 1, -1);
  if (!rawProps.trim()) return block;
  const map = new Map();
  for (const part of rawProps.split(',')) {
    const eq = part.indexOf('=');
    if (eq > 0) {
      map.set(part.slice(0, eq).trim(), part.slice(eq + 1).trim());
    }
  }
  transformFn(map);
  const serialized = [...map.entries()].map(([k, v]) => `${k}=${v}`).join(',');
  return `${id}[${serialized}]`;
}

function rotateBlockState(block, quarterTurns) {
  const k = ((quarterTurns | 0) % 4 + 4) % 4;
  if (k === 0) return block;
  return transformBlockProps(block, (props) => {
    const f = props.get('facing');
    if (FACINGS.includes(f)) {
      props.set('facing', FACINGS[(FACINGS.indexOf(f) + k) % 4]);
    }
    const axis = props.get('axis');
    if ((k & 1) === 1 && (axis === 'x' || axis === 'z')) {
      props.set('axis', axis === 'x' ? 'z' : 'x');
    }
    const rot = props.get('rotation');
    if (rot !== undefined && /^\d+$/.test(rot)) {
      props.set('rotation', String((parseInt(rot, 10) + k * 4) % 16));
    }
    // Rotate directional boolean/connection props (fences, panes, walls, redstone)
    const dirKeys = FACINGS.filter((d) => props.has(d));
    if (dirKeys.length > 0) {
      const oldVals = Object.fromEntries(FACINGS.map((d) => [d, props.get(d)]));
      for (let i = 0; i < 4; i++) {
        const src = FACINGS[i];
        const dst = FACINGS[(i + k) % 4];
        if (oldVals[src] !== undefined) props.set(dst, oldVals[src]);
      }
    }
  });
}

function mirrorBlockState(block, axisArg) {
  const ax = String(axisArg || 'x').toLowerCase();
  return transformBlockProps(block, (props) => {
    const f = props.get('facing');
    if (ax === 'x' || ax === 'front_back') {
      if (MIRROR_X_FACE[f]) props.set('facing', MIRROR_X_FACE[f]);
      swapProps(props, 'east', 'west');
      flipHandedProp(props, 'hinge', 'left', 'right');
      flipStairShape(props);
    } else if (ax === 'z' || ax === 'left_right') {
      if (MIRROR_Z_FACE[f]) props.set('facing', MIRROR_Z_FACE[f]);
      swapProps(props, 'north', 'south');
      flipHandedProp(props, 'hinge', 'left', 'right');
      flipStairShape(props);
    } else if (ax === 'y') {
      if (f === 'up') props.set('facing', 'down');
      else if (f === 'down') props.set('facing', 'up');
      flipHandedProp(props, 'half', 'top', 'bottom');
      flipHandedProp(props, 'type', 'top', 'bottom');
    }
  });
}

function swapProps(props, a, b) {
  if (props.has(a) || props.has(b)) {
    const va = props.get(a);
    const vb = props.get(b);
    if (vb !== undefined) props.set(a, vb);
    if (va !== undefined) props.set(b, va);
  }
}

function flipHandedProp(props, key, v1, v2) {
  const cur = props.get(key);
  if (cur === v1) props.set(key, v2);
  else if (cur === v2) props.set(key, v1);
}

function flipStairShape(props) {
  const s = props.get('shape');
  const pairs = {
    inner_left: 'inner_right',
    inner_right: 'inner_left',
    outer_left: 'outer_right',
    outer_right: 'outer_left',
  };
  if (pairs[s]) props.set('shape', pairs[s]);
}

function packCoordKey(x, y, z) {
  return (BigInt(x + 33554432) << 42n) | (BigInt(y + 4096) << 26n) | BigInt(z + 33554432);
}

function unpackCoordKey(key) {
  const x = Number((key >> 42n) - 33554432n);
  const y = Number(((key >> 26n) & 0xFFFFn) - 4096n);
  const z = Number((key & 0x3FFFFFFn) - 33554432n);
  return { x, y, z };
}

function normalizeBlockId(block) {
  const s = String(block || '').trim();
  if (!s || s === 'air') return 'minecraft:air';
  return s.includes(':') ? s : `minecraft:${s}`;
}

function maybeBundleSource(scriptPath, rawCode, forceMake) {
  const looksLikeToolkitScript =
    /\b(?:room|solid|decorate|hall|wallX|wallZ|declareRoom|programType|fixWindows|stamp)\s*\(/.test(rawCode);
  const alreadyBundled = /\bfunction\s+rotOffset\s*\(/.test(rawCode) || /\bfunction\s+solid\s*\(/.test(rawCode);
  if (!forceMake && (!looksLikeToolkitScript || alreadyBundled)) {
    return { code: rawCode, bundled: false };
  }
  if (!fs.existsSync(TOOLKIT_DIR)) {
    if (forceMake) throw new Error(`Workshop toolkit not found at ${TOOLKIT_DIR}`);
    return { code: rawCode, bundled: false };
  }
  const chunks = TOOLKIT_LIBS.map((rel) => fs.readFileSync(path.join(TOOLKIT_DIR, rel), 'utf8'));
  chunks.push(rawCode);
  return { code: chunks.join('\n'), bundled: true };
}

function runVerificationGates(scriptPath, code, bundled) {
  const verifyJs = path.join(TOOLKIT_DIR, 'verify.js');
  if (!fs.existsSync(verifyJs)) {
    throw new Error(`verify.js not found at ${verifyJs}`);
  }
  let targetForVerify = scriptPath;
  let tempPath = null;
  let tempTargetPath = null;
  if (bundled) {
    const dir = path.dirname(scriptPath);
    const base = path.basename(scriptPath, '.js');
    const tempBase = `.mcaibridge-verify-${base}-${Date.now()}`;
    tempPath = path.join(dir, `${tempBase}.js`);
    fs.writeFileSync(tempPath, code, 'utf8');
    const origTarget = path.join(dir, `${base}.form-target.json`);
    if (fs.existsSync(origTarget)) {
      tempTargetPath = path.join(dir, `${tempBase}.form-target.json`);
      fs.copyFileSync(origTarget, tempTargetPath);
    }
    targetForVerify = tempPath;
  }
  try {
    const res = spawnSync(process.execPath, [verifyJs, targetForVerify], { encoding: 'utf8' });
    if (res.status !== 0) {
      const output = (res.stdout || '') + (res.stderr || '');
      throw new Error(`Workshop verify.js failed (exit ${res.status}):\n${output.slice(-2500)}`);
    }
    return { verified: true };
  } finally {
    if (tempTargetPath && fs.existsSync(tempTargetPath)) {
      try { fs.unlinkSync(tempTargetPath); } catch {}
    }
    if (tempPath && fs.existsSync(tempPath)) {
      try { fs.unlinkSync(tempPath); } catch {}
    }
  }
}

async function resolveAnchor(runDir, flags) {
  if (flags['at-look']) {
    const { response } = await dispatch(runDir, 'player', {}, flags);
    if (!response.ok) throw new Error(`Failed to query player look target: ${response.error}`);
    const hit = response.data.longRaycast || response.data.crosshairTarget;
    if (!hit || hit.type !== 'BLOCK' || !hit.blockPos) {
      throw new Error('Crosshair/longRaycast is MISS; look at a ground block or specify --x --y --z.');
    }
    return {
      x: hit.blockPos.x,
      y: hit.blockPos.y + 1,
      z: hit.blockPos.z,
      source: 'longRaycast+1',
    };
  }
  if (flags['at-player']) {
    const { response } = await dispatch(runDir, 'player', {}, flags);
    if (!response.ok) throw new Error(`Failed to query player pos: ${response.error}`);
    const bp = response.data.blockPos;
    return { x: bp.x, y: bp.y, z: bp.z, source: 'player.blockPos' };
  }
  if (typeof flags.offset === 'string') {
    const parts = flags.offset.split(',').map((s) => parseInt(s.trim(), 10));
    if (parts.length !== 3 || parts.some(Number.isNaN)) {
      throw new Error('--offset must be x,y,z integers');
    }
    return { x: parts[0], y: parts[1], z: parts[2], source: 'offset' };
  }
  if (flags.x !== undefined || flags.y !== undefined || flags.z !== undefined) {
    if (flags.y === undefined) throw new Error('Explicit placement requires --y (ground Y = G).');
    return {
      x: flags.x !== undefined ? parseInt(flags.x, 10) : 0,
      y: parseInt(flags.y, 10),
      z: flags.z !== undefined ? parseInt(flags.z, 10) : 0,
      source: 'explicit-xyz',
    };
  }
  if (flags['dry-run']) {
    return { x: 0, y: 64, z: 0, source: 'dry-run-default' };
  }
  throw new Error('Specify placement target: --at-look, --at-player, --offset=x,y,z, --x/--y/--z, or --dry-run.');
}

function executeDsl(code, scriptPath, groundY) {
  const MAX_FILL_VOL = 1_000_000;
  const MAX_UNIQUE_VOXELS = 400_000;
  const voxels = new Map();
  const titles = [];
  const notes = [];
  const callCounts = { fill: 0, set: 0, clear: 0 };

  let minX = Infinity, maxX = -Infinity;
  let minY = Infinity, maxY = -Infinity;
  let minZ = Infinity, maxZ = -Infinity;

  function touch(x, y, z) {
    if (x < minX) minX = x; if (x > maxX) maxX = x;
    if (y < minY) minY = y; if (y > maxY) maxY = y;
    if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
  }

  function putVoxel(x, y, z, block) {
    touch(x, y, z);
    voxels.set(packCoordKey(x, y, z), block);
    if (voxels.size > MAX_UNIQUE_VOXELS) {
      throw new Error(`Script exceeded ${MAX_UNIQUE_VOXELS} touched voxels.`);
    }
  }

  const sandbox = {
    G: groundY,
    Math,
    console: { log() {}, warn() {}, error() {} },
    fill(x0, y0, z0, x1, y1, z1, block) {
      callCounts.fill++;
      const ax = Math.min(x0 | 0, x1 | 0), bx = Math.max(x0 | 0, x1 | 0);
      const ay = Math.min(y0 | 0, y1 | 0), by = Math.max(y0 | 0, y1 | 0);
      const az = Math.min(z0 | 0, z1 | 0), bz = Math.max(z0 | 0, z1 | 0);
      const vol = (bx - ax + 1) * (by - ay + 1) * (bz - az + 1);
      if (vol > MAX_FILL_VOL) {
        throw new Error(`Single fill() volume ${vol} exceeds safety limit ${MAX_FILL_VOL}`);
      }
      const norm = normalizeBlockId(block);
      for (let y = ay; y <= by; y++) {
        for (let z = az; z <= bz; z++) {
          for (let x = ax; x <= bx; x++) {
            putVoxel(x, y, z, norm);
          }
        }
      }
    },
    set(x, y, z, block) {
      callCounts.set++;
      putVoxel(x | 0, y | 0, z | 0, normalizeBlockId(block));
    },
    clear(x0, y0, z0, x1, y1, z1) {
      callCounts.clear++;
      const ax = Math.min(x0 | 0, x1 | 0), bx = Math.max(x0 | 0, x1 | 0);
      const ay = Math.min(y0 | 0, y1 | 0), by = Math.max(y0 | 0, y1 | 0);
      const az = Math.min(z0 | 0, z1 | 0), bz = Math.max(z0 | 0, z1 | 0);
      const vol = (bx - ax + 1) * (by - ay + 1) * (bz - az + 1);
      if (vol > MAX_FILL_VOL) {
        throw new Error(`Single clear() volume ${vol} exceeds safety limit ${MAX_FILL_VOL}`);
      }
      for (let y = ay; y <= by; y++) {
        for (let z = az; z <= bz; z++) {
          for (let x = ax; x <= bx; x++) {
            putVoxel(x, y, z, 'minecraft:air');
          }
        }
      }
    },
    mirrorBlock: mirrorBlockState,
    rotateBlock: rotateBlockState,
    title(t) { titles.push(String(t)); },
    note(t) { notes.push(String(t)); },
    inspectPath() {},
    inspectBuilding() {},
  };
  sandbox.globalThis = sandbox;
  sandbox.window = sandbox;

  vm.createContext(sandbox);
  new vm.Script(code, { filename: scriptPath }).runInContext(sandbox, { timeout: 180000 });

  let auditOutput = null;
  if (typeof sandbox.audit === 'function') {
    auditOutput = String(sandbox.audit());
  }

  return {
    voxels,
    titles,
    notes,
    auditOutput,
    callCounts,
    bbox: voxels.size > 0 ? { minX, maxX, minY, maxY, minZ, maxZ } : null,
  };
}

async function runBuildScript(argv) {
  const { positionals, flags } = parseArgs(argv, [
    'run-dir', 'x', 'y', 'z', 'offset', 'batch-size', 'dimension',
  ]);
  if (positionals.length < 1) {
    throw new Error(
      'Usage: node run-build.js <script.js> [--at-look | --at-player | --x=X --y=Y --z=Z | --offset=x,y,z] [--center] [--make] [--verify] [--dry-run] [--batch-size=15000]'
    );
  }

  const scriptPath = path.resolve(positionals[0]);
  if (!fs.existsSync(scriptPath)) {
    throw new Error(`Build script not found: ${scriptPath}`);
  }

  const runDir = typeof flags['run-dir'] === 'string' ? flags['run-dir'] : DEFAULT_RUN_DIR;
  const rawCode = fs.readFileSync(scriptPath, 'utf8');
  const { code, bundled } = maybeBundleSource(scriptPath, rawCode, Boolean(flags.make));

  let verified = false;
  if (flags.verify) {
    runVerificationGates(scriptPath, code, bundled);
    verified = true;
  }

  const anchor = await resolveAnchor(runDir, flags);
  const sim = executeDsl(code, scriptPath, anchor.y);

  let shiftX = anchor.x;
  let shiftZ = anchor.z;
  if (flags.center && sim.bbox) {
    const midX = Math.floor((sim.bbox.minX + sim.bbox.maxX) / 2);
    const midZ = Math.floor((sim.bbox.minZ + sim.bbox.maxZ) / 2);
    shiftX = anchor.x - midX;
    shiftZ = anchor.z - midZ;
  }

  const blockCounts = {};
  const edits = [];
  for (const [key, block] of sim.voxels.entries()) {
    const pos = unpackCoordKey(key);
    edits.push({
      x: pos.x + shiftX,
      y: pos.y,
      z: pos.z + shiftZ,
      block,
    });
    if (block !== 'minecraft:air') {
      const base = block.replace(/\[.*$/, '');
      blockCounts[base] = (blockCounts[base] || 0) + 1;
    }
  }
  // Place bottom-up so supporting blocks exist before upper slabs/carpets/decor
  edits.sort((a, b) => a.y - b.y || a.z - b.z || a.x - b.x);

  const nonAirCount = Object.values(blockCounts).reduce((a, b) => a + b, 0);
  const batchSize = Math.max(1, Math.min(50000, parseInt(flags['batch-size'] || '15000', 10)));
  const totalBatches = Math.ceil(edits.length / batchSize);

  const summary = {
    script: scriptPath,
    bundledWithToolkitLibs: bundled,
    verified11Gates: verified,
    title: sim.titles[0] || null,
    notes: sim.notes,
    auditOutput: sim.auditOutput,
    anchor,
    appliedShift: { x: shiftX, y: 0, z: shiftZ, centered: Boolean(flags.center) },
    worldBounds: sim.bbox
      ? {
          minX: sim.bbox.minX + shiftX,
          maxX: sim.bbox.maxX + shiftX,
          minY: sim.bbox.minY,
          maxY: sim.bbox.maxY,
          minZ: sim.bbox.minZ + shiftZ,
          maxZ: sim.bbox.maxZ + shiftZ,
        }
      : null,
    callCounts: sim.callCounts,
    uniqueVoxels: edits.length,
    nonAirVoxels: nonAirCount,
    uniqueBlockTypes: Object.keys(blockCounts).length,
    plannedBatches: totalBatches,
  };

  if (flags['dry-run']) {
    return { dryRun: true, ...summary, blockPalette: blockCounts };
  }

  let totalChanged = 0;
  let totalSkipped = 0;
  let undoStepsPushed = 0;
  let lastUndoDepth = 0;
  let transportUsed = null;

  for (let i = 0; i < edits.length; i += batchSize) {
    const chunk = edits.slice(i, i + batchSize);
    const params = {
      blocks: chunk,
      ...(typeof flags.dimension === 'string' ? { dimension: flags.dimension } : {}),
    };
    const { transport, response } = await dispatch(runDir, 'set_blocks', params, flags, {
      timeoutMs: 15000,
      ipcTimeoutMs: 20000,
    });
    transportUsed = transport;
    if (!response.ok) {
      throw new Error(`Batch ${Math.floor(i / batchSize) + 1}/${totalBatches} failed: ${response.error}`);
    }
    const batchChanged = response.data.changed || 0;
    totalChanged += batchChanged;
    totalSkipped += response.data.skipped || 0;
    if (batchChanged > 0) undoStepsPushed++;
    lastUndoDepth = response.data.undoDepth || lastUndoDepth;
  }

  return {
    dryRun: false,
    transport: transportUsed,
    ...summary,
    placedSummary: {
      changed: totalChanged,
      skipped: totalSkipped,
      undoStepsToRevert: undoStepsPushed,
      currentUndoDepth: lastUndoDepth,
    },
  };
}

if (require.main === module) {
  runBuildScript(process.argv.slice(2))
    .then((res) => {
      console.log(JSON.stringify(res, null, 2));
    })
    .catch((err) => {
      console.error(err.message || String(err));
      process.exit(1);
    });
}

module.exports = {
  runBuildScript,
  rotateBlockState,
  mirrorBlockState,
};
