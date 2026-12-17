'use strict';

const fs = require('fs');
const http = require('http');
const path = require('path');
const crypto = require('crypto');

const DEFAULT_RUN_DIR =
  process.env.MC_RUN_DIR ||
  'D:\\mc\\PCL全版本\\.minecraft\\versions\\1.20.4-Fabric_0.17.2 拍摄建筑服务器';
const HTTP_HOST = process.env.MC_BRIDGE_HOST || '127.0.0.1';
const HTTP_PORT = parseInt(process.env.MC_BRIDGE_PORT || '18080', 10);
const BRIDGE_URL = process.env.MC_BRIDGE_URL || '';
const BRIDGE_TOKEN = process.env.MC_BRIDGE_TOKEN || '';

function parseArgs(argv, valueFlagNames = ['run-dir', 'url', 'token']) {
  const positionals = [];
  const flags = {};
  const valueFlags = new Set([...valueFlagNames, 'url', 'token']);
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a.startsWith('--')) {
      const eq = a.indexOf('=');
      if (eq > 2) {
        flags[a.slice(2, eq)] = a.slice(eq + 1);
      } else {
        const k = a.slice(2);
        const next = argv[i + 1];
        if (next !== undefined && !next.startsWith('--') && valueFlags.has(k)) {
          flags[k] = next;
          i++;
        } else {
          flags[k] = true;
        }
      }
    } else {
      positionals.push(a);
    }
  }
  return { positionals, flags };
}

function callHttp(action, params, timeoutMs = 5000, flags = {}) {
  return new Promise((resolve, reject) => {
    const payload = JSON.stringify({ action, params });
    const rawUrl = flags.url || BRIDGE_URL;
    const token = flags.token || BRIDGE_TOKEN;

    let hostname = HTTP_HOST;
    let port = HTTP_PORT;
    let reqPath = '/api/action';
    if (rawUrl) {
      const parsed = new URL(rawUrl.includes('://') ? rawUrl : `http://${rawUrl}`);
      hostname = parsed.hostname;
      port = parsed.port ? parseInt(parsed.port, 10) : 80;
      const basePath = parsed.pathname.replace(/\/+$/, '');
      reqPath = `${basePath}/api/action`;
    }

    const headers = {
      'Content-Type': 'application/json',
      'Content-Length': Buffer.byteLength(payload),
    };
    if (token) {
      headers['X-Bridge-Token'] = token;
    }

    const req = http.request(
      {
        hostname,
        port,
        path: reqPath,
        method: 'POST',
        headers,
        timeout: timeoutMs,
      },
      (res) => {
        let data = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => (data += chunk));
        res.on('end', () => {
          try {
            resolve({ transport: 'http', response: JSON.parse(data) });
          } catch (e) {
            reject(new Error(`Invalid JSON from HTTP bridge: ${e.message}`));
          }
        });
      }
    );
    req.on('timeout', () => {
      req.destroy(new Error(`HTTP timeout (${timeoutMs}ms)`));
    });
    req.on('error', reject);
    req.write(payload);
    req.end();
  });
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

async function callIpc(runDir, action, params, timeoutMs = 10000) {
  const bridgeDir = path.join(runDir, 'mcaibridge');
  const reqDir = path.join(bridgeDir, 'requests');
  const respDir = path.join(bridgeDir, 'responses');
  fs.mkdirSync(reqDir, { recursive: true });
  fs.mkdirSync(respDir, { recursive: true });

  const id = `cli_${Date.now()}_${crypto.randomBytes(4).toString('hex')}`;
  const reqTmp = path.join(reqDir, `${id}.json.tmp`);
  const reqFile = path.join(reqDir, `${id}.json`);
  const respFile = path.join(respDir, `${id}.json`);

  fs.writeFileSync(reqTmp, JSON.stringify({ id, action, params }), 'utf8');
  fs.renameSync(reqTmp, reqFile);

  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (fs.existsSync(respFile)) {
      const raw = fs.readFileSync(respFile, 'utf8');
      try {
        const parsed = JSON.parse(raw);
        try { fs.unlinkSync(respFile); } catch {}
        return { transport: 'file-ipc', response: parsed };
      } catch {
        // Wait a tick if file write is completing
      }
    }
    await sleep(25);
  }
  try { fs.unlinkSync(reqFile); } catch {}
  throw new Error(`Timed out waiting for File IPC response (${timeoutMs}ms) in ${bridgeDir}`);
}

async function dispatch(runDir, action, params, flags = {}, opts = {}) {
  const httpTimeout = opts.timeoutMs || 5000;
  const ipcTimeout = Math.max(httpTimeout, opts.ipcTimeoutMs || 10000);
  if (!flags.ipc) {
    try {
      return await callHttp(action, params, httpTimeout, flags);
    } catch (httpErr) {
      if (flags.http || flags.url || BRIDGE_URL) throw httpErr;
    }
  }
  return await callIpc(runDir, action, params, ipcTimeout);
}

module.exports = {
  DEFAULT_RUN_DIR,
  HTTP_HOST,
  HTTP_PORT,
  parseArgs,
  callHttp,
  callIpc,
  dispatch,
};
