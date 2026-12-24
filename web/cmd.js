/* Entende o que foi falado ou digitado e transforma em jogada de xadrez. */
(function (root) {
  var LETRA = {
    a: 'a', ah: 'a',
    b: 'b', be: 'b', bi: 'b',
    c: 'c', ce: 'c', se: 'c', ci: 'c',
    d: 'd', de: 'd', di: 'd',
    e: 'e', eh: 'e',
    f: 'f', efe: 'f', fe: 'f',
    g: 'g', ge: 'g', je: 'g', gi: 'g',
    h: 'h', aga: 'h', aca: 'h', haga: 'h'
  };
  var NUM = {
    '1': 1, um: 1, uma: 1, primeira: 1,
    '2': 2, dois: 2, duas: 2,
    '3': 3, tres: 3,
    '4': 4, quatro: 4,
    '5': 5, cinco: 5,
    '6': 6, seis: 6, meia: 6,
    '7': 7, sete: 7,
    '8': 8, oito: 8
  };
  var PECA = {
    peao: 'p', peoes: 'p', piao: 'p',
    cavalo: 'n', cavalinho: 'n',
    bispo: 'b',
    torre: 'r',
    dama: 'q', rainha: 'q',
    rei: 'k'
  };
  var NOME = { p: 'Peão', n: 'Cavalo', b: 'Bispo', r: 'Torre', q: 'Dama', k: 'Rei' };

  function limpa(t) {
    return String(t || '').toLowerCase()
      .normalize('NFD').replace(/[\u0300-\u036f]/g, '')
      .replace(/([a-h])\s*[-–]\s*([1-8])/g, '$1$2')
      .replace(/[^a-z0-9 ]+/g, ' ')
      .replace(/\s+/g, ' ').trim();
  }

  function parse(texto) {
    var t = limpa(texto);
    if (!t) return { kind: 'none' };
    if (/\b(desfaz|desfazer|desfaca|voltar|volta|anular)\b/.test(t)) return { kind: 'undo' };
    if (/\b(novo jogo|reinicia|reiniciar|recomeca|recomecar|comecar de novo)\b/.test(t)) return { kind: 'reset' };
    if (/\broque\b/.test(t)) {
      return { kind: 'castle', side: /\b(grande|longo|comprido|dama|rainha)\b/.test(t) ? 'q' : 'k' };
    }
    var tk = t.split(' ');
    var casas = [], pecas = [];
    for (var i = 0; i < tk.length; i++) {
      var w = tk[i], m;
      if ((m = /^([a-h])([1-8])([a-h])([1-8])$/.exec(w))) { casas.push(m[1] + m[2], m[3] + m[4]); continue; }
      if ((m = /^([a-h])([1-8])$/.exec(w))) { casas.push(w); continue; }
      if (LETRA[w] && i + 1 < tk.length && NUM[tk[i + 1]]) { casas.push(LETRA[w] + NUM[tk[i + 1]]); i++; continue; }
      if (PECA[w]) pecas.push(PECA[w]);
    }
    if (casas.length >= 2) {
      var pr = null;
      for (var j = pecas.length - 1; j >= 0; j--) if ('qrbn'.indexOf(pecas[j]) >= 0) { pr = pecas[j]; break; }
      return { kind: 'move', from: casas[0], to: casas[casas.length - 1], piece: null, promo: pr };
    }
    if (casas.length === 1) {
      return { kind: 'move', from: null, to: casas[0], piece: pecas[0] || null, promo: pecas[1] && 'qrbn'.indexOf(pecas[1]) >= 0 ? pecas[1] : null };
    }
    return { kind: 'none', heard: t };
  }

  /* Recebe o comando e a lista de jogadas legais (chess.js, verbose). */
  function resolve(cmd, legais) {
    if (cmd.kind === 'castle') {
      var r = legais.filter(function (m) { return m.flags.indexOf(cmd.side) >= 0; });
      return r.length ? { move: r[0] } : { error: 'O roque ' + (cmd.side === 'k' ? 'pequeno' : 'grande') + ' não é possível agora.' };
    }
    if (cmd.kind !== 'move') return { error: 'Não entendi a jogada. Tente "e2 para e4" ou "cavalo f3".' };
    var c = legais.filter(function (m) {
      return m.to === cmd.to && (!cmd.from || m.from === cmd.from) && (!cmd.piece || m.piece === cmd.piece);
    });
    if (!c.length) {
      if (cmd.from) return { error: 'Não dá para jogar de ' + cmd.from + ' para ' + cmd.to + '.' };
      var fem = cmd.piece === 'r' || cmd.piece === 'q';
      return { error: (cmd.piece ? (fem ? 'Nenhuma ' : 'Nenhum ') + NOME[cmd.piece].toLowerCase() + (fem ? ' sua' : ' seu') : 'Nenhuma peça sua') + ' pode ir para ' + cmd.to + '.' };
    }
    var origens = {};
    c.forEach(function (m) { origens[m.from] = 1; });
    var lista = Object.keys(origens);
    if (lista.length > 1 && !cmd.piece) {
      var peoes = c.filter(function (m) { return m.piece === 'p'; });
      var op = {};
      peoes.forEach(function (m) { op[m.from] = 1; });
      if (Object.keys(op).length === 1) { c = peoes; lista = Object.keys(op); }
    }
    if (lista.length > 1) {
      return { error: 'Mais de uma peça pode ir para ' + cmd.to + ' (' + lista.join(' ou ') + '). Diga a casa de saída, por exemplo "' + lista[0] + ' para ' + cmd.to + '".' };
    }
    var promo = cmd.promo || 'q';
    var esc = c.filter(function (m) { return !m.promotion || m.promotion === promo; });
    return { move: esc[0] || c[0] };
  }

  var api = { parse: parse, resolve: resolve, NOME: NOME, limpa: limpa };
  root.Comando = api;
  if (typeof module !== 'undefined') module.exports = api;
})(typeof window !== 'undefined' ? window : globalThis);
