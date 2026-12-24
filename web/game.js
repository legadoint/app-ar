/* Lógica do jogo e da tela. O app Android desenha o tabuleiro em AR e
   manda para cá a voz e os toques; este arquivo decide as jogadas. */
{
const $ = id => document.getElementById(id);
const N = window.Nativo || null;          // ponte com o app Android
const game = new Chess();
const NOME = Comando.NOME;
const FILES = 'abcdefgh';
const S = { size: 1.0, vsAI: false, talk: true, show2d: false, sel: null, listening: false, thinking: false, placed: false, tracking: 'searching', quality: '', adjusting: false };

/* ---------- Guardar a partida ---------- */
function save() {
  try { localStorage.setItem('xadrez-ar', JSON.stringify({ pgn: game.pgn(), size: S.size, vsAI: S.vsAI, talk: S.talk, show2d: S.show2d })); } catch (e) {}
}
function restore() {
  let d = null;
  try { d = JSON.parse(localStorage.getItem('xadrez-ar') || 'null'); } catch (e) {}
  if (!d) return;
  if (typeof d.pgn === 'string' && d.pgn) { try { if (!game.load_pgn(d.pgn)) game.reset(); } catch (e) { game.reset(); } }
  if (typeof d.size === 'number') S.size = Math.min(3, Math.max(0.4, d.size));
  S.vsAI = !!d.vsAI; S.talk = d.talk !== false; S.show2d = !!d.show2d;
}

/* ---------- Ids das peças (para o app animar a peça certa) ---------- */
let ids = {}, nextId = 1;
function resetIds() {
  ids = {};
  const b = game.board();
  for (let r = 0; r < 8; r++) for (let f = 0; f < 8; f++) if (b[r][f]) ids[FILES[f] + (8 - r)] = nextId++;
}
function moveIds(r) {
  const id = ids[r.from]; delete ids[r.from];
  let cap = r.to;
  if (r.flags.indexOf('e') >= 0) cap = r.to[0] + r.from[1];
  if (r.captured) delete ids[cap];
  ids[r.to] = id;
  if (r.flags.indexOf('k') >= 0 || r.flags.indexOf('q') >= 0) {
    const rank = r.from[1], k = r.flags.indexOf('k') >= 0;
    const a = (k ? 'h' : 'a') + rank, b = (k ? 'f' : 'd') + rank;
    ids[b] = ids[a]; delete ids[a];
  }
}

/* ---------- Mandar a cena para o app ---------- */
function marks() {
  const out = [];
  const h = game.history({ verbose: true });
  if (h.length) { const l = h[h.length - 1]; out.push({ sq: l.from, k: 'last' }, { sq: l.to, k: 'last' }); }
  if (game.in_check()) {
    const b = game.board();
    for (let r = 0; r < 8; r++) for (let f = 0; f < 8; f++) { const c = b[r][f]; if (c && c.type === 'k' && c.color === game.turn()) out.push({ sq: FILES[f] + (8 - r), k: 'chk' }); }
  }
  if (S.sel) {
    out.push({ sq: S.sel, k: 'sel' });
    game.moves({ square: S.sel, verbose: true }).forEach(m => out.push({ sq: m.to, k: m.captured ? 'ring' : 'dot' }));
  }
  return out;
}
function sendScene(snap) {
  const pieces = [];
  const b = game.board();
  for (let r = 0; r < 8; r++) for (let f = 0; f < 8; f++) {
    const c = b[r][f]; if (!c) continue;
    const sq = FILES[f] + (8 - r);
    if (!ids[sq]) ids[sq] = nextId++;
    pieces.push({ id: ids[sq], t: c.type, c: c.color, sq });
  }
  const mk = marks();
  if (N) N.setScene(JSON.stringify({ snap: !!snap, pieces, marks: mk }));
  draw2d(mk);
}

/* ---------- Tabuleiro 2D (fora do app, ou quando você liga nos ajustes) ---------- */
const GLYPH = { k: '♚', q: '♛', r: '♜', b: '♝', n: '♞', p: '♟' };
function draw2d(mk) {
  const el = $('b2d');
  el.hidden = !(S.show2d || !N);
  if (el.hidden) return;
  const sel = {}, tgt = {};
  mk.forEach(m => { if (m.k === 'sel') sel[m.sq] = 1; if (m.k === 'dot' || m.k === 'ring') tgt[m.sq] = 1; });
  const b = game.board(); let html = '';
  for (let r = 0; r < 8; r++) for (let f = 0; f < 8; f++) {
    const sq = FILES[f] + (8 - r), c = b[r][f];
    html += '<div data-sq="' + sq + '" class="' + ((r + f) % 2 ? 'd' : 'l') + (sel[sq] ? ' s' : '') + (tgt[sq] ? ' t' : '') + (c && c.color === 'w' ? ' w' : '') + '">' + (c ? GLYPH[c.type] : '') + '</div>';
  }
  el.innerHTML = html;
}
$('b2d').addEventListener('click', e => { const d = e.target.closest('[data-sq]'); if (d) tapSquare(d.dataset.sq); });

/* ---------- Jogadas ---------- */
function nomeJogada(m) {
  if (m.flags.indexOf('k') >= 0) return 'Roque pequeno';
  if (m.flags.indexOf('q') >= 0) return 'Roque grande';
  let s = NOME[m.piece] + ' ' + m.from + ' para ' + m.to;
  if (m.captured) s += ', captura ' + NOME[m.captured].toLowerCase();
  if (m.promotion) s += ', vira ' + NOME[m.promotion].toLowerCase();
  return s;
}
function falar(t) {
  if (!S.talk || !N) return;
  try { N.speak(t.replace(/\b([a-h])([1-8])\b/g, '$1 $2')); } catch (e) {}
}
function play(m, fromAI) {
  if (S.thinking && !fromAI) return false;
  const r = game.move({ from: m.from, to: m.to, promotion: m.promotion || 'q' });
  if (!r) return false;
  S.sel = null;
  moveIds(r);
  sendScene(false); status(); save();
  const txt = nomeJogada(r);
  $('last').textContent = (r.color === 'w' ? 'Brancas: ' : 'Pretas: ') + txt;
  falar(txt + (game.in_checkmate() ? '. Xeque-mate' : game.in_check() ? '. Xeque' : ''));
  if (S.vsAI && game.turn() === 'b' && !game.game_over()) { S.thinking = true; status(); setTimeout(aiMove, 650); }
  return true;
}
function status() {
  let t;
  if (game.in_checkmate()) t = 'Xeque-mate! ' + (game.turn() === 'w' ? 'Pretas' : 'Brancas') + ' vencem';
  else if (game.in_draw() || game.in_stalemate()) t = 'Empate';
  else if (S.thinking) t = 'O celular está pensando…';
  else t = (game.in_check() ? 'Xeque! ' : '') + 'Vez das ' + (game.turn() === 'w' ? 'brancas' : 'pretas');
  $('status').textContent = t;
}
function comando(texto, alts) {
  let erro = null;
  for (const t of [texto].concat(alts || [])) {
    const c = Comando.parse(t);
    if (c.kind === 'undo') { desfazer(); return true; }
    if (c.kind === 'reset') { novoJogo(); return true; }
    if (c.kind === 'none') { erro = erro || 'Não entendi "' + t + '". Tente "e2 para e4" ou "cavalo f3".'; continue; }
    if (S.thinking) { toast('Espere o celular jogar.'); return true; }
    if (game.game_over()) { toast('A partida acabou. Diga "novo jogo".'); return true; }
    const r = Comando.resolve(c, game.moves({ verbose: true }));
    if (r.move) { play(r.move); return true; }
    erro = erro || r.error;
  }
  toast(erro); falar(erro.replace(/".*?"/g, ''));
  return false;
}
function desfazer() {
  if (S.thinking) return;
  game.undo();
  if (S.vsAI && game.turn() === 'b') game.undo();
  S.sel = null; resetIds(); sendScene(true); status(); save();
  $('last').textContent = 'Jogada desfeita';
}
function novoJogo() { game.reset(); S.sel = null; S.thinking = false; resetIds(); sendScene(true); status(); save(); $('last').textContent = 'Novo jogo'; }
function tapSquare(sq) {
  if (!sq || S.thinking || game.game_over()) return;
  if (S.sel) {
    const m = game.moves({ square: S.sel, verbose: true }).find(x => x.to === sq);
    if (m) { play(m); return; }
  }
  const c = game.get(sq);
  S.sel = c && c.color === game.turn() && S.sel !== sq ? sq : null;
  sendScene(false);
}

/* ---------- Adversário simples (pretas) ---------- */
const VAL = { p: 100, n: 310, b: 320, r: 500, q: 900, k: 0 };
function evalBoard() {
  let s = 0; const b = game.board();
  for (let r = 0; r < 8; r++) for (let f = 0; f < 8; f++) {
    const c = b[r][f]; if (!c) continue;
    let v = VAL[c.type] + (c.type !== 'k' ? (3.5 - Math.abs(3.5 - f)) * 4 + (3.5 - Math.abs(3.5 - r)) * 3 : 0);
    if (c.type === 'p') v += (c.color === 'w' ? (6 - r) : (r - 1)) * 6;
    s += c.color === 'b' ? v : -v;
  }
  return s;
}
function search(d, a, b, max) {
  if (game.in_checkmate()) return max ? -99999 : 99999;
  if (game.in_draw()) return 0;
  if (!d) return evalBoard();
  const ms = game.moves();
  if (max) { let best = -Infinity; for (const m of ms) { game.move(m); best = Math.max(best, search(d - 1, a, b, false)); game.undo(); a = Math.max(a, best); if (a >= b) break; } return best; }
  let best = Infinity; for (const m of ms) { game.move(m); best = Math.min(best, search(d - 1, a, b, true)); game.undo(); b = Math.min(b, best); if (a >= b) break; } return best;
}
function aiMove() {
  const ms = game.moves({ verbose: true }).sort(() => Math.random() - .5);
  let best = null, bv = -Infinity;
  for (const m of ms) { game.move(m.san); const v = search(1, bv, Infinity, false); game.undo(); if (v > bv) { bv = v; best = m; } }
  S.thinking = false;
  if (best) play(best, true); else status();
}

/* ---------- Mensagens que chegam do app ---------- */
window.onNative = function (ev) {
  if (!ev || typeof ev !== 'object') return;
  if (ev.type === 'tracking') { S.tracking = ev.state; S.placed = ev.state === 'placed'; ui(); }
  else if (ev.type === 'quality') {
    const q = String(ev.q || '');
    if (q === 'marker' && S.quality !== 'marker' && !S.sawMarker) { S.sawMarker = true; toast('Achei a folha. O tabuleiro fica preso nela, e você pode andar em volta.', 5000); }
    if (q === 'gyro' && S.quality !== 'gyro') toast('Este piso tem poucos detalhes para eu seguir. O tabuleiro gira certo, mas vai junto se você andar. Num piso com desenho, como taco, ladrilho ou tapete, ele fica preso.', 8000);
    S.quality = q; ui();
  }
  else if (ev.type === 'corners') { if (S.adjusting && Array.isArray(ev.pts)) placeHandles(ev.pts); }
  else if (ev.type === 'size') { const m = Number(ev.m); if (m > 0) { S.size = Math.round(m * 10) / 10; save(); $('sizeQ').textContent = S.size.toFixed(1).replace('.', ',') + ' m'; } }
  else if (ev.type === 'tap') { if (ev.sq) tapSquare(ev.sq); }
  else if (ev.type === 'speech') {
    $('heard').textContent = '“' + String(ev.text || '') + '”';
    if (ev.final) comando(String(ev.text || ''), Array.isArray(ev.alts) ? ev.alts.map(String) : []);
  }
  else if (ev.type === 'speechState') { S.listening = !!ev.on; ui(); }
  else if (ev.type === 'message') { toast(String(ev.text || ''), 6000); }
  else if (ev.type === 'version') { $('ver').textContent = 'Jogo versão ' + ev.content + ' · App versão ' + ev.app; }
};

/* ---------- Ajustar os cantos com o dedo ---------- */
const handles = Array.from(document.querySelectorAll('.hd'));
let dragging = -1;
function placeHandles(pts) {
  pts.forEach((p, i) => {
    if (i === dragging || !handles[i] || !Array.isArray(p)) return;
    handles[i].style.left = (Number(p[0]) * window.innerWidth) + 'px';
    handles[i].style.top = (Number(p[1]) * window.innerHeight) + 'px';
  });
}
function setAdjust(on) {
  S.adjusting = !!on; dragging = -1;
  if (N && N.adjust) N.adjust(S.adjusting);
  $('handles').hidden = !S.adjusting;
  if (S.adjusting) toast('Arraste as bolinhas até os cantos ficarem onde você quer no chão.', 5000);
  ui();
}
handles.forEach((h, i) => {
  h.addEventListener('pointerdown', e => { dragging = i; try { h.setPointerCapture(e.pointerId); } catch (x) {} e.preventDefault(); });
  h.addEventListener('pointermove', e => {
    if (dragging !== i) return;
    h.style.left = e.clientX + 'px'; h.style.top = e.clientY + 'px';
    if (N && N.corner) N.corner(i, e.clientX / window.innerWidth, e.clientY / window.innerHeight);
  });
  const end = () => { if (dragging === i) dragging = -1; };
  h.addEventListener('pointerup', end); h.addEventListener('pointercancel', end);
});
$('bAdj').addEventListener('click', () => setAdjust(!S.adjusting));

/* ---------- Tela ---------- */
function ui() {
  const placing = N && !S.placed;
  $('bPlace').hidden = !N || S.adjusting;
  $('bAdj').hidden = !(N && S.placed && N.adjust);
  $('bAdj').textContent = S.adjusting ? 'Pronto' : 'Ajustar cantos';
  $('bAdj').classList.toggle('hot', S.adjusting);
  $('bPlace').textContent = S.placed ? 'Mover tabuleiro' : 'Colocar aqui';
  const weak = N && S.placed && (S.quality === 'weak' || S.quality === 'gyro');
  $('hint').hidden = !(placing || weak);
  if (placing) $('hint').textContent = S.tracking === 'found' ? 'Aponte para a folha com os códigos no chão. Sem a folha, aponte para o chão e toque em Colocar aqui.' : S.tracking === 'nosensor' ? 'Não consegui ler o giroscópio do celular.' : S.tracking === 'nocamera' ? 'A câmera não está disponível.' : 'Aponte o celular para a folha com os códigos, deitada no chão.';
  else if (weak) $('hint').textContent = S.quality === 'gyro' ? 'Sem a folha na tela: fique parado ou aponte de novo para a folha.' : 'Mova o celular mais devagar e deixe a folha aparecer na tela.';
  $('mic').classList.toggle('on', S.listening);
  $('mic').setAttribute('aria-pressed', S.listening ? 'true' : 'false');
  $('micT').textContent = S.listening ? 'Ouvindo…' : 'Falar jogada';
  $('sizeQ').textContent = S.size.toFixed(1).replace('.', ',') + ' m';
  $('vsAI').checked = S.vsAI; $('talk').checked = S.talk; $('show2d').checked = S.show2d;
}
let tt = null;
function toast(t, ms) { const el = $('toast'); el.textContent = t; el.hidden = false; clearTimeout(tt); tt = setTimeout(() => { el.hidden = true; }, ms || 4200); }
function openSheet(id) { closeSheets(); $(id).hidden = false; }
function closeSheets() { document.querySelectorAll('.sheet').forEach(s => { s.hidden = true; }); }
function setSize(v) { S.size = Math.round(Math.min(3, Math.max(0.4, v)) * 10) / 10; if (N) N.setSize(S.size); ui(); save(); }

$('tap').addEventListener('click', e => { if (N && !S.adjusting) N.tap(e.clientX / window.innerWidth, e.clientY / window.innerHeight); });
$('bPlace').addEventListener('click', () => { if (!N) return; if (S.placed) { setAdjust(false); N.unplace(); } else if (!N.place()) toast('Ainda não achei o chão. Mova o celular devagar, apontando para o piso.'); });
$('sMinus').addEventListener('click', () => setSize(S.size - (S.size > 1 ? 0.2 : 0.1)));
$('sPlus').addEventListener('click', () => setSize(S.size + (S.size >= 1 ? 0.2 : 0.1)));
$('bUndo').addEventListener('click', desfazer);
$('bNew').addEventListener('click', () => openSheet('confirm'));
$('yesNew').addEventListener('click', () => { novoJogo(); closeSheets(); });
$('bSet').addEventListener('click', () => openSheet('settings'));
$('bHelp').addEventListener('click', () => openSheet('help'));
if ($('bHome')) $('bHome').addEventListener('click', () => { if (N) N.listen(false); location.href = 'index.html'; });
document.querySelectorAll('[data-close]').forEach(b => b.addEventListener('click', closeSheets));
$('vsAI').addEventListener('change', e => { S.vsAI = e.target.checked; save(); if (S.vsAI && game.turn() === 'b' && !game.game_over()) { S.thinking = true; status(); setTimeout(aiMove, 500); } });
$('talk').addEventListener('change', e => { S.talk = e.target.checked; save(); });
$('show2d').addEventListener('change', e => { S.show2d = e.target.checked; save(); sendScene(false); });
$('mic').addEventListener('click', () => {
  if (!N) { toast('A voz funciona dentro do app no celular. Aqui, digite a jogada.'); return; }
  N.listen(!S.listening);
});
$('f').addEventListener('submit', e => {
  e.preventDefault();
  const v = $('cmd').value.trim(); if (!v) return;
  $('heard').textContent = '“' + v + '”';
  if (comando(v)) $('cmd').value = '';
  $('cmd').blur();
});

/* ---------- Início ---------- */
restore();
resetIds();
if (!N) document.body.classList.add('preview');
if (N) { if (N.setMode) N.setMode('chess'); N.setModels(JSON.stringify(window.MODELS)); N.setSize(S.size); N.ready(); }
sendScene(true); status(); ui();
}
