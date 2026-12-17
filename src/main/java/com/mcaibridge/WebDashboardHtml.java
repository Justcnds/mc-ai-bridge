package com.mcaibridge;

public final class WebDashboardHtml {
    private WebDashboardHtml() {
    }

    public static final String HTML = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>MC AI Bridge · 1.20.4 Real-Time Telemetry & Builder</title>
  <style>
    :root {
      --bg: #0d1117;
      --panel: #161b22;
      --border: #2b3240;
      --text: #e6edf3;
      --muted: #8b949e;
      --accent: #3fb950;
      --blue: #58a6ff;
      --warn: #d29922;
      --danger: #f85149;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      padding: 18px;
      font-family: ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
      background: var(--bg);
      color: var(--text);
    }
    header {
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      align-items: center;
      gap: 12px;
      margin-bottom: 16px;
      padding-bottom: 12px;
      border-bottom: 1px solid var(--border);
    }
    h1 { font-size: 18px; margin: 0; display: flex; align-items: center; gap: 10px; }
    .badge {
      font-size: 12px;
      padding: 3px 8px;
      border-radius: 999px;
      background: rgba(63,185,80,0.15);
      color: var(--accent);
      border: 1px solid rgba(63,185,80,0.35);
    }
    .grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
      gap: 14px;
    }
    .card {
      background: var(--panel);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 14px;
    }
    .card h2 {
      font-size: 13px;
      text-transform: uppercase;
      letter-spacing: .06em;
      color: var(--muted);
      margin: 0 0 10px;
    }
    .kv {
      display: grid;
      grid-template-columns: 115px 1fr;
      gap: 6px 10px;
      font-size: 13px;
    }
    .kv .k { color: var(--muted); }
    .mono { font-family: ui-monospace, SFMono-Regular, Consolas, monospace; }
    .coords {
      font-size: 20px;
      font-weight: 700;
      color: var(--blue);
      margin-bottom: 8px;
    }
    .row { display: flex; gap: 8px; flex-wrap: wrap; margin-top: 8px; }
    input, select, button {
      background: #0d1117;
      color: var(--text);
      border: 1px solid var(--border);
      border-radius: 6px;
      padding: 7px 10px;
      font-size: 13px;
    }
    button {
      cursor: pointer;
      background: #21262d;
      font-weight: 600;
    }
    button:hover { border-color: var(--blue); }
    button.primary { background: #238636; border-color: #2ea043; }
    pre {
      background: #0d1117;
      border: 1px solid var(--border);
      border-radius: 6px;
      padding: 10px;
      font-size: 12px;
      overflow: auto;
      max-height: 240px;
      margin: 8px 0 0;
    }
    canvas {
      border: 1px solid var(--border);
      border-radius: 6px;
      background: #0d1117;
      image-rendering: pixelated;
    }
    .pill {
      display: inline-block;
      background: #0d1117;
      border: 1px solid var(--border);
      border-radius: 6px;
      padding: 3px 7px;
      margin: 2px 4px 2px 0;
      font-size: 12px;
    }
  </style>
</head>
<body>
  <header>
    <h1>MC AI Bridge <span id="connBadge" class="badge">Connecting...</span></h1>
    <div class="row" style="margin:0;align-items:center;">
      <label class="mono" style="font-size:12px;">
        <input type="checkbox" id="autoRefresh" checked /> Auto Poll (500ms)
      </label>
      <button onclick="refreshAll()">Refresh Now</button>
    </div>
  </header>

  <div class="grid">
    <section class="card">
      <h2>Player Telemetry</h2>
      <div class="coords mono" id="coords">-- / -- / --</div>
      <div class="kv">
        <div class="k">Player</div><div id="pName" class="mono">-</div>
        <div class="k">World / Dim</div><div id="pWorld" class="mono">-</div>
        <div class="k">Biome</div><div id="pBiome" class="mono">-</div>
        <div class="k">Look (Yaw/Pitch)</div><div id="pRot" class="mono">-</div>
        <div class="k">Mode / Flight</div><div id="pMode" class="mono">-</div>
        <div class="k">Main Hand</div><div id="pHand" class="mono">-</div>
        <div class="k">Crosshair (5m)</div><div id="pCross" class="mono">-</div>
        <div class="k">Long Ray (256m)</div><div id="pRay" class="mono">-</div>
      </div>
    </section>

    <section class="card">
      <h2>Quick Assisted Build &amp; Undo</h2>
      <div class="row">
        <input id="cmdInput" class="mono" style="flex:1;" placeholder="Command without /, e.g. time query daytime" />
        <button class="primary" onclick="runCmd()">Run</button>
      </div>
      <div class="row">
        <input id="searchInput" class="mono" style="flex:1;" placeholder="Search blocks e.g. yuushya / oak" />
        <button onclick="searchBlocks()">Search</button>
        <button onclick="doUndo()">Undo</button>
        <button onclick="doRedo()">Redo</button>
      </div>
      <pre id="actionOut" class="mono">Ready.</pre>
    </section>

    <section class="card">
      <h2>Top-Down Surface Map (Radius <span id="mapRad">12</span>)</h2>
      <div class="row" style="margin-bottom:8px;align-items:center;">
        <input id="radiusInput" type="number" min="4" max="32" value="12" style="width:76px;" />
        <button onclick="scanMap()">Scan Surface</button>
        <span id="surfaceLegend" class="mono" style="font-size:12px;color:var(--muted);"></span>
      </div>
      <canvas id="mapCanvas" width="250" height="250"></canvas>
    </section>

    <section class="card">
      <h2>Nearby Block Palette</h2>
      <div id="palette" class="mono">Scanning...</div>
      <h2 style="margin-top:14px;">Nearby Entities (Radius 32)</h2>
      <div id="entities" class="mono">-</div>
    </section>
  </div>

  <script>
    const $ = id => document.getElementById(id);

    async function api(path, body) {
      const opts = body !== undefined
        ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }
        : { method: 'GET' };
      const res = await fetch(path, opts);
      return await res.json();
    }

    function colorForBlock(id) {
      if (!id || id === 'minecraft:air' || id === 'minecraft:cave_air') return '#0d1117';
      let h = 0;
      for (let i = 0; i < id.length; i++) h = (h * 31 + id.charCodeAt(i)) >>> 0;
      if (id.includes('grass')) return '#4ea84b';
      if (id.includes('water')) return '#2f7ed8';
      if (id.includes('stone') || id.includes('deepslate')) return '#6e7681';
      if (id.includes('wood') || id.includes('log') || id.includes('planks')) return '#9a6b3e';
      if (id.includes('sand')) return '#d9c589';
      if (id.includes('leaves')) return '#2d7a36';
      const hue = h % 360;
      return `hsl(${hue}, 52%, 48%)`;
    }

    async function pollPlayer() {
      try {
        const [st, pl] = await Promise.all([api('/api/status'), api('/api/player')]);
        const badge = $('connBadge');
        if (!st.ok || !pl.ok) {
          badge.textContent = 'No Active World';
          badge.style.color = '#d29922';
          return;
        }
        badge.textContent = (st.data.paused ? 'PAUSED · ' : 'LIVE · ') + (st.data.worldName || 'World');
        badge.style.color = st.data.paused ? '#d29922' : '#3fb950';

        const p = pl.data;
        $('coords').textContent = `${p.pos.x.toFixed(2)}  /  ${p.pos.y.toFixed(2)}  /  ${p.pos.z.toFixed(2)}  (Block ${p.blockPos.x}, ${p.blockPos.y}, ${p.blockPos.z})`;
        $('pName').textContent = p.name;
        $('pWorld').textContent = `${p.dimension} (${st.data.worldName || '-'})`;
        $('pBiome').textContent = p.biome || '-';
        $('pRot').textContent = `${p.yaw.toFixed(1)}° / ${p.pitch.toFixed(1)}° (${p.facing})`;
        $('pMode').textContent = `${p.gameMode} | fly=${p.abilities.flying} mayBuild=${p.abilities.mayBuild}`;
        $('pHand').textContent = p.mainHand ? `${p.mainHand.id} x${p.mainHand.count}` : 'empty';
        $('pCross').textContent = formatHit(p.crosshairTarget);
        $('pRay').textContent = formatHit(p.longRaycast);
      } catch (e) {
        $('connBadge').textContent = 'Disconnected';
        $('connBadge').style.color = '#f85149';
      }
    }

    function formatHit(h) {
      if (!h || h.type === 'MISS') return 'MISS';
      if (h.type === 'BLOCK') return `${h.blockId} @ (${h.blockPos.x}, ${h.blockPos.y}, ${h.blockPos.z}) [${h.face}]`;
      if (h.type === 'ENTITY') return `${h.entityType} (${h.entityName})`;
      return h.type;
    }

    async function scanMap() {
      const r = Math.max(4, Math.min(32, parseInt($('radiusInput').value || '12', 10)));
      $('mapRad').textContent = r;
      const res = await api(`/api/blocks/scan?radius=${r}&height=8&mode=both`);
      if (!res.ok) return;
      const d = res.data;
      const hm = d.heightmap || [];
      const size = r * 2 + 1;
      const canvas = $('mapCanvas');
      const ctx = canvas.getContext('2d');
      const cell = Math.floor(canvas.width / size);
      ctx.clearRect(0, 0, canvas.width, canvas.height);

      for (const cellInfo of hm) {
        const gx = cellInfo.x - d.center.x + r;
        const gz = cellInfo.z - d.center.z + r;
        ctx.fillStyle = colorForBlock(cellInfo.topBlock);
        ctx.fillRect(gx * cell, gz * cell, cell, cell);
      }
      ctx.strokeStyle = '#ff4444';
      ctx.lineWidth = 2;
      ctx.strokeRect(r * cell, r * cell, cell, cell);
      $('surfaceLegend').textContent = `${hm.length} surface cols, Y ${d.minY}..${d.maxY}`;

      const entries = Object.entries(d.counts || {}).sort((a, b) => b[1] - a[1]).slice(0, 18);
      $('palette').innerHTML = entries.map(([k, v]) => `<span class="pill">${k}: ${v}</span>`).join('');

      const ent = await api('/api/entities?radius=32');
      if (ent.ok) {
        $('entities').innerHTML = (ent.data.entities || []).slice(0, 14)
          .map(e => `<span class="pill">${e.type} (${e.pos.x.toFixed(1)}, ${e.pos.y.toFixed(1)}, ${e.pos.z.toFixed(1)})</span>`)
          .join('') || 'None within 32m';
      }
    }

    async function runCmd() {
      const cmd = $('cmdInput').value.trim();
      if (!cmd) return;
      const res = await api('/api/command', { command: cmd });
      $('actionOut').textContent = JSON.stringify(res, null, 2);
    }

    async function searchBlocks() {
      const q = $('searchInput').value.trim();
      const res = await api('/api/blocks/search?q=' + encodeURIComponent(q) + '&limit=40');
      $('actionOut').textContent = JSON.stringify(res, null, 2);
    }

    async function doUndo() {
      $('actionOut').textContent = JSON.stringify(await api('/api/undo', {}), null, 2);
      scanMap();
    }

    async function doRedo() {
      $('actionOut').textContent = JSON.stringify(await api('/api/redo', {}), null, 2);
      scanMap();
    }

    function refreshAll() {
      pollPlayer();
      scanMap();
    }

    refreshAll();
    setInterval(() => {
      if ($('autoRefresh').checked) pollPlayer();
    }, 500);
    setInterval(() => {
      if ($('autoRefresh').checked) scanMap();
    }, 2500);
  </script>
</body>
</html>
""";
}
