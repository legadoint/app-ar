/* Visualizador de modelos 3D em cima da folha. O app Android desenha; aqui ficam os botões e os gestos. */
{
const $ = id => document.getElementById(id);
const N = window.Nativo || null;
const LIST_URL = 'https://raw.githubusercontent.com/legadoint/app-ar/main/modelos/lista.json';
const S = { size: 0.4, placed: false, tracking: '', quality: '', model: null, anims: [], anim: -1, last: '' };
const ok = !!(N && N.loadModel);

function save() { try { localStorage.setItem('viewer', JSON.stringify({ size: S.size, last: S.last })); } catch (e) {} }
function restore() {
  try { const d = JSON.parse(localStorage.getItem('viewer') || 'null'); if (d) { if (d.size > 0) S.size = d.size; if (typeof d.last === 'string') S.last = d.last; } } catch (e) {}
}
let tt = null;
function toast(t, ms) { const el = $('toast'); el.textContent = t; el.hidden = false; clearTimeout(tt); tt = setTimeout(() => { el.hidden = true; }, ms || 4200); }
function cm(m) { return m < 1 ? Math.round(m * 100) + ' cm' : m.toFixed(2).replace('.', ',') + ' m'; }
function info(t, s) { $('title').textContent = t; $('sub').textContent = s || ''; }

function ui() {
  $('sizeQ').textContent = cm(S.size);
  $('bPlace').hidden = !N || S.placed;
  $('bAnim').hidden = !S.anims.length;
  $('bAnim').textContent = S.anim >= 0 ? 'Animação: ' + S.anims[S.anim] : 'Animação: parada';
  const h = $('hint');
  if (!ok) { h.hidden = false; h.textContent = N ? 'Atualize o app para ver modelos 3D.' : 'Abra no app Xadrez no chão, no celular.'; return; }
  if (!S.placed) { h.hidden = false; h.textContent = S.tracking === 'found' ? 'Aponte para a folha com os códigos. Sem a folha, aponte para o chão e toque em Colocar aqui.' : 'Aponte para a folha com os códigos, deitada no chão.'; }
  else if (S.quality === 'weak' || S.quality === 'gyro') { h.hidden = false; h.textContent = 'Deixe a folha aparecer na tela para o modelo ficar firme.'; }
  else h.hidden = true;
}

window.onNative = function (ev) {
  if (!ev || typeof ev !== 'object') return;
  if (ev.type === 'tracking') { S.tracking = String(ev.state || ''); S.placed = S.tracking === 'placed'; ui(); }
  else if (ev.type === 'quality') { S.quality = String(ev.q || ''); ui(); }
  else if (ev.type === 'size') { const m = Number(ev.m); if (m > 0) { S.size = m; save(); ui(); } }
  else if (ev.type === 'message') toast(String(ev.text || ''), 6000);
  else if (ev.type === 'model') {
    const st = String(ev.state || '');
    if (st === 'loading') info(String(ev.name || 'Modelo'), String(ev.text || 'Abrindo…'));
    else if (st === 'error') { info(String(ev.name || 'Modelo'), 'Não abriu'); toast(String(ev.text || 'Não consegui abrir o modelo.'), 8000); }
    else if (st === 'ready') {
      S.model = String(ev.name || '');
      S.anims = Array.isArray(ev.anims) ? ev.anims.map(String) : [];
      S.anim = typeof ev.anim === 'number' ? ev.anim : -1;
      info(S.model, Number(ev.tris || 0).toLocaleString('pt-BR') + ' triângulos' + (S.anims.length ? ' · ' + S.anims.length + ' animação(ões)' : ''));
      ui();
    }
  }
};

/* ---------- lista de modelos ---------- */
async function openList() {
  $('list').hidden = false;
  const box = $('items');
  box.innerHTML = '<p class="small">Carregando a lista…</p>';
  try {
    const r = await fetch(LIST_URL + '?t=' + Date.now(), { cache: 'no-store' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const d = await r.json();
    const items = Array.isArray(d.modelos) ? d.modelos : [];
    box.textContent = '';
    if (!items.length) { box.innerHTML = '<p class="small">A pasta de modelos está vazia.</p>'; return; }
    for (const m of items) {
      if (!m || typeof m.arquivo !== 'string') continue;
      const b = document.createElement('button'); b.className = 'item';
      const t = document.createElement('b'); t.textContent = String(m.nome || m.arquivo);
      const s = document.createElement('span');
      s.textContent = [m.mb ? String(m.mb).replace('.', ',') + ' MB' : '', m.credito ? String(m.credito) : ''].filter(Boolean).join(' · ');
      b.append(t, s);
      b.addEventListener('click', () => { closeSheets(); load(m.arquivo); });
      box.append(b);
    }
  } catch (e) {
    box.innerHTML = '<p class="small">Não consegui baixar a lista. Confira a internet e tente de novo.</p>';
  }
}
function load(file) {
  if (!ok) { toast('Atualize o app para ver modelos 3D.'); return; }
  S.last = file; save();
  N.loadModel(file);
}
function closeSheets() { document.querySelectorAll('.sheet').forEach(s => { s.hidden = true; }); }

/* ---------- gestos ---------- */
const pts = new Map();
let pinch = null;
function two() { const a = [...pts.values()]; return { d: Math.hypot(a[1].x - a[0].x, a[1].y - a[0].y), ang: Math.atan2(a[1].y - a[0].y, a[1].x - a[0].x) }; }
const T = $('touch');
T.addEventListener('pointerdown', e => {
  pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
  try { T.setPointerCapture(e.pointerId); } catch (x) {}
  if (!ok) return;
  if (pts.size === 1) N.drag(true, e.clientX / innerWidth, e.clientY / innerHeight);
  if (pts.size === 2) pinch = two();
});
T.addEventListener('pointermove', e => {
  if (!pts.has(e.pointerId) || !ok) return;
  pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
  if (pts.size === 1) N.drag(false, e.clientX / innerWidth, e.clientY / innerHeight);
  else if (pts.size === 2 && pinch) {
    const n = two();
    let da = n.ang - pinch.ang; if (da > Math.PI) da -= 2 * Math.PI; if (da < -Math.PI) da += 2 * Math.PI;
    if (pinch.d > 10) N.pinch(n.d / pinch.d, da);
    pinch = n;
  }
});
function up(e) {
  pts.delete(e.pointerId);
  pinch = null;
  if (pts.size === 1 && ok) { const p = [...pts.values()][0]; N.drag(true, p.x / innerWidth, p.y / innerHeight); }
}
T.addEventListener('pointerup', up); T.addEventListener('pointercancel', up);

/* ---------- botões ---------- */
function setSize(m) { S.size = Math.min(5, Math.max(0.03, m)); if (N && N.setModelSize) N.setModelSize(S.size); save(); ui(); }
$('sMinus').addEventListener('click', () => setSize(S.size / 1.25));
$('sPlus').addEventListener('click', () => setSize(S.size * 1.25));
$('bList').addEventListener('click', openList);
$('bPick').addEventListener('click', () => { if (ok) N.pickModel(); else toast('Atualize o app para ver modelos 3D.'); });
$('bAnim').addEventListener('click', () => {
  if (!S.anims.length) return;
  S.anim = S.anim + 1 >= S.anims.length ? -1 : S.anim + 1;
  N.setAnim(S.anim); ui();
});
$('bReset').addEventListener('click', () => { if (N) N.unplace(); });
$('bPlace').addEventListener('click', () => { if (N && !N.place()) toast('Aponte para o chão, um pouco à frente.'); });
$('bHome').addEventListener('click', () => { location.href = 'index.html'; });
$('bHelp').addEventListener('click', () => { closeSheets(); $('help').hidden = false; });
document.querySelectorAll('[data-close]').forEach(b => b.addEventListener('click', closeSheets));

/* ---------- início ---------- */
restore();
if (!N) document.body.classList.add('preview');
if (ok) { N.setMode('model'); N.setModelSize(S.size); }
if (N) N.ready();
ui();
if (ok && S.last) load(S.last);
}
