#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');
const { DEFAULT_RUN_DIR, parseArgs, dispatch } = require('./bridge-client');
const { runBuildScript } = require('./run-build');

function toActionAndParams(pos, flags) {
  const cmd = (pos[0] || '').toLowerCase();
  switch (cmd) {
    case 'status':
      return ['status', {}];
    case 'player':
      return ['player', {}];
    case 'world':
      return ['world', pos[1] ? { dimension: pos[1] } : {}];
    case 'search':
      return [
        'search_blocks',
        {
          q: pos[1] || '',
          limit: pos[2] ? parseInt(pos[2], 10) : 50,
          ...(pos[3] ? { namespace: pos[3] } : {}),
        },
      ];
    case 'scan':
      return [
        'scan_blocks',
        {
          radius: pos[1] ? parseInt(pos[1], 10) : 8,
          height: pos[2] ? parseInt(pos[2], 10) : (pos[1] ? Math.min(8, parseInt(pos[1], 10)) : 8),
          mode: pos[3] || 'both',
          ...(flags.air ? { includeAir: true } : {}),
          ...(flags.limit ? { limit: parseInt(flags.limit, 10) } : {}),
        },
      ];
    case 'scan-box':
      if (pos.length < 7) throw new Error('Usage: scan-box <x1> <y1> <z1> <x2> <y2> <z2> [mode]');
      return [
        'scan_blocks',
        {
          x1: parseInt(pos[1], 10),
          y1: parseInt(pos[2], 10),
          z1: parseInt(pos[3], 10),
          x2: parseInt(pos[4], 10),
          y2: parseInt(pos[5], 10),
          z2: parseInt(pos[6], 10),
          mode: pos[7] || 'both',
          ...(flags.air ? { includeAir: true } : {}),
          ...(flags.limit ? { limit: parseInt(flags.limit, 10) } : {}),
        },
      ];
    case 'entities':
      return [
        'entities',
        {
          radius: pos[1] ? parseFloat(pos[1]) : 32,
          ...(pos[2] ? { type: pos[2] } : {}),
        },
      ];
    case 'set':
      if (pos.length < 5) throw new Error('Usage: set <x> <y> <z> <blockState>');
      return [
        'set_blocks',
        {
          x: parseInt(pos[1], 10),
          y: parseInt(pos[2], 10),
          z: parseInt(pos[3], 10),
          block: pos[4],
        },
      ];
    case 'fill':
      if (pos.length < 8) throw new Error('Usage: fill <x1> <y1> <z1> <x2> <y2> <z2> <blockState> [mode] [filter]');
      return [
        'fill_blocks',
        {
          x1: parseInt(pos[1], 10),
          y1: parseInt(pos[2], 10),
          z1: parseInt(pos[3], 10),
          x2: parseInt(pos[4], 10),
          y2: parseInt(pos[5], 10),
          z2: parseInt(pos[6], 10),
          block: pos[7],
          ...(pos[8] ? { mode: pos[8] } : {}),
          ...(pos[9] ? { filter: pos[9] } : {}),
        },
      ];
    case 'shape':
      if (pos.length < 7) throw new Error('Usage: shape <sphere|dome|cylinder|pyramid|line> <cx> <cy> <cz> <radius> <blockState>');
      return [
        'build_shape',
        {
          shape: pos[1],
          cx: parseInt(pos[2], 10),
          cy: parseInt(pos[3], 10),
          cz: parseInt(pos[4], 10),
          radius: parseInt(pos[5], 10),
          block: pos[6],
          ...(flags.height ? { height: parseInt(flags.height, 10) } : {}),
          ...(flags.hollow ? { hollow: true } : {}),
        },
      ];
    case 'clone':
      if (pos.length < 10) throw new Error('Usage: clone <x1> <y1> <z1> <x2> <y2> <z2> <destX> <destY> <destZ>');
      return [
        'clone_blocks',
        {
          x1: parseInt(pos[1], 10),
          y1: parseInt(pos[2], 10),
          z1: parseInt(pos[3], 10),
          x2: parseInt(pos[4], 10),
          y2: parseInt(pos[5], 10),
          z2: parseInt(pos[6], 10),
          destX: parseInt(pos[7], 10),
          destY: parseInt(pos[8], 10),
          destZ: parseInt(pos[9], 10),
          ...(flags.rotateY ? { rotateY: parseInt(flags.rotateY, 10) } : {}),
          ...(flags.mirror ? { mirror: flags.mirror } : {}),
          ...(flags.air ? { includeAir: true } : {}),
        },
      ];
    case 'undo':
      return ['undo', { steps: pos[1] ? parseInt(pos[1], 10) : 1 }];
    case 'redo':
      return ['redo', { steps: pos[1] ? parseInt(pos[1], 10) : 1 }];
    case 'tp':
      if (pos.length < 4) throw new Error('Usage: tp <x> <y> <z> [yaw] [pitch] [dimension]');
      return [
        'tp',
        {
          x: parseFloat(pos[1]),
          y: parseFloat(pos[2]),
          z: parseFloat(pos[3]),
          ...(pos[4] !== undefined ? { yaw: parseFloat(pos[4]) } : {}),
          ...(pos[5] !== undefined ? { pitch: parseFloat(pos[5]) } : {}),
          ...(pos[6] ? { dimension: pos[6] } : {}),
        },
      ];
    case 'cmd':
      if (pos.length < 2) throw new Error('Usage: cmd "<command>"');
      return ['command', { command: pos.slice(1).join(' ') }];
    case 'action':
      if (pos.length < 2) throw new Error('Usage: action <name> [jsonParams]');
      return [pos[1], pos[2] ? JSON.parse(pos[2]) : {}];
    default:
      throw new Error(
        'Commands: status | live | player | world | search <q> | scan [r] [h] [mode] | scan-box ... | entities [r] | set x y z block | fill ... | shape ... | clone ... | undo | redo | tp x y z | cmd "..." | run-build <script.js> ... | action name json'
      );
  }
}

(async () => {
  if ((process.argv[2] || '').toLowerCase() === 'run-build') {
    const res = await runBuildScript(process.argv.slice(3));
    console.log(JSON.stringify(res, null, 2));
    return;
  }

  const { positionals, flags } = parseArgs(process.argv.slice(2));
  const runDir = typeof flags['run-dir'] === 'string' ? flags['run-dir'] : DEFAULT_RUN_DIR;

  if (positionals[0] === 'live') {
    const livePath = path.join(runDir, 'mcaibridge', 'live_state.json');
    if (!fs.existsSync(livePath)) {
      console.error(`live_state.json not found yet at ${livePath}`);
      process.exit(1);
    }
    const raw = fs.readFileSync(livePath, 'utf8');
    console.log(JSON.stringify(JSON.parse(raw), null, 2));
    return;
  }

  const [action, params] = toActionAndParams(positionals, flags);
  const { transport, response } = await dispatch(runDir, action, params, flags);
  console.log(JSON.stringify({ transport, ...response }, null, 2));
  if (!response.ok) {
    process.exit(1);
  }
})().catch((err) => {
  console.error(err.message || String(err));
  process.exit(1);
});
