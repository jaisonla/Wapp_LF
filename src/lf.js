/* Grupo da LF ("Atualização de Serviços LF").
   - Registra tudo o que chega no grupo em dados/lf-mensagens.jsonl, com número de ordem (seq), quem mandou e quando.
   - Áudios: transcritos pela Groq. Fotos: baixadas, guardadas em dados/fotos-lf e enviadas ao GitHub
     (FOTOS_REPO, pasta FOTOS_PASTA/AAAA-MM-DD/), para o app LF usar como "github:caminho".
   - Pendências: perguntas e propostas de lançamento que o Claude publica no grupo, citando mensagens.
     Quem responde citando a pendência é ligado a ela (campo respondePendencia).
   O Claude lê e escreve pelo conector MCP; o robô não interpreta nada sozinho. */
import fs from 'node:fs';
import path from 'node:path';
import { downloadMediaMessage, normalizeMessageContent, getContentType } from 'baileys';
import { config } from './config.js';
import * as agenda from './agenda.js';
import * as github from './github.js';
import { foiEnviadaPeloScript } from './enviadas.js';
import { transcrever } from './groq.js';

const PASTA = process.env.PASTA_DADOS || 'dados';
const ARQ = path.join(PASTA, 'lf-mensagens.jsonl');
const ARQ_ESTADO = path.join(PASTA, 'lf-estado.json');
const ARQ_PEND = path.join(PASTA, 'lf-pendencias.json');
const ARQ_RESP = path.join(PASTA, 'lf-respostas.jsonl');
const PASTA_FOTOS = path.join(PASTA, 'fotos-lf');
const FUSO = 'America/Porto_Velho';
const JANELA_SEG = 24 * 60 * 60;          // ignora mensagens com mais de 24 h (histórico reenviado na conexão)
const MAX_TEXTO = 4000;
fs.mkdirSync(PASTA_FOTOS, { recursive: true });

export const ativo = () => !!config.grupoLF;

/* ---------- estado ---------- */
let estado = { ultimoSeq: 0, lidoAte: 0, grupoId: null, grupoNome: null, proximaPendencia: 1, fotosPendentes: [] };
try { estado = { ...estado, ...JSON.parse(fs.readFileSync(ARQ_ESTADO, 'utf8')) }; } catch {}
if (config.grupoLF.endsWith('@g.us')) estado.grupoId = config.grupoLF;

let pendencias = [];
try { pendencias = JSON.parse(fs.readFileSync(ARQ_PEND, 'utf8')); if (!Array.isArray(pendencias)) pendencias = []; } catch {}

function gravarJson(arq, obj) {
  fs.writeFileSync(arq + '.tmp', JSON.stringify(obj, null, 1));
  fs.renameSync(arq + '.tmp', arq);
}
const salvarEstado = () => gravarJson(ARQ_ESTADO, estado);
const salvarPendencias = () => gravarJson(ARQ_PEND, pendencias);

const vistos = new Set();
(function carregar() {
  for (const r of lerArquivo().slice(-5000)) { if (r.id) vistos.add(r.id); estado.ultimoSeq = Math.max(estado.ultimoSeq, r.seq || 0); }
})();

function lerArquivo() {
  try {
    return fs.readFileSync(ARQ, 'utf8').split('\n').filter(Boolean)
      .map(l => { try { return JSON.parse(l); } catch { return null; } }).filter(Boolean);
  } catch { return []; }
}

function gravar(reg) {
  const r = { seq: ++estado.ultimoSeq, ...reg, registrado: new Date().toISOString() };
  fs.appendFileSync(ARQ, JSON.stringify(r) + '\n');
  salvarEstado();
  return r;
}

/* ---------- datas e nomes ---------- */
const diaLocal = ms => new Date(ms).toLocaleDateString('en-CA', { timeZone: FUSO });
const horaLocal = ms => new Date(ms).toLocaleString('sv-SE', { timeZone: FUSO }).slice(0, 16);
const normalizar = s => String(s || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/\s+/g, ' ').trim();
const slug = s => normalizar(s).replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 24) || 'sem-nome';
const corta = s => { s = String(s || ''); return s.length > MAX_TEXTO ? s.slice(0, MAX_TEXTO) + '…' : s; };

/* ---------- grupo ---------- */
/** Recebe a lista de grupos do robô e descobre o id do grupo da LF pelo nome (GRUPO_LF). */
export function resolverGrupo(lista = []) {
  if (!ativo()) return null;
  if (config.grupoLF.endsWith('@g.us')) {
    const g = lista.find(x => x.id === config.grupoLF);
    if (g && g.nome !== estado.grupoNome) { estado.grupoNome = g.nome; salvarEstado(); }
    return estado.grupoId;
  }
  const alvo = normalizar(config.grupoLF);
  const achados = lista.filter(g => normalizar(g.nome) === alvo);
  if (achados.length === 1) {
    if (estado.grupoId !== achados[0].id || estado.grupoNome !== achados[0].nome) {
      estado.grupoId = achados[0].id; estado.grupoNome = achados[0].nome; salvarEstado();
      console.log(`[lf] grupo "${achados[0].nome}" = ${achados[0].id}`);
    }
  } else if (achados.length > 1) {
    console.error(`[lf] há ${achados.length} grupos chamados "${config.grupoLF}". Ponha o id do certo em GRUPO_LF.`);
  } else if (!estado.grupoId) {
    console.error(`[lf] o robô não participa de nenhum grupo chamado "${config.grupoLF}". Adicione o número do robô ao grupo.`);
  }
  return estado.grupoId;
}

export const grupo = () => ({ configurado: config.grupoLF, id: estado.grupoId, nome: estado.grupoNome });

/* ---------- quem mandou ---------- */
const numeroLimpo = jid => jid && jid.endsWith('@s.whatsapp.net') ? jid.split('@')[0].split(':')[0] : null;

function autorDe(m, sock) {
  const k = m.key || {};
  let numero = null;
  if (k.fromMe) numero = numeroLimpo((sock.user?.id || '').replace(/:\d+@/, '@')) || config.numeroRobo || null;
  else {
    for (const c of [k.participantAlt, k.participant, m.participant].filter(Boolean)) {
      numero = numeroLimpo(c) || agenda.porId(c)?.numero || null;
      if (numero) break;
    }
  }
  const nome = (numero && config.pessoasLF.get(agenda.chaveNumero(numero)))
    || (numero && agenda.nomeManual(numero)) || m.pushName
    || (numero && agenda.nomeDe(agenda.porNumero(numero))) || (numero ? '+' + numero : 'Desconhecido');
  return { autor: nome, numero };
}

/* ---------- conteúdo ---------- */
function extrair(m) {
  const c = normalizeMessageContent(m.message);
  if (!c) return null;
  const tipo = getContentType(c);
  const v = c[tipo] || {};
  const base = { respondendo: v.contextInfo?.stanzaId || null };
  switch (tipo) {
    case 'conversation': return { ...base, tipo: 'texto', texto: corta(c.conversation) };
    case 'extendedTextMessage': return { ...base, tipo: 'texto', texto: corta(v.text) };
    case 'audioMessage': return { ...base, tipo: 'audio', duracaoSeg: v.seconds || null, mimetype: v.mimetype || 'audio/ogg' };
    case 'imageMessage': return { ...base, tipo: 'imagem', texto: corta(v.caption), mimetype: v.mimetype || 'image/jpeg', tamanho: Number(v.fileLength?.low ?? v.fileLength ?? 0) || null };
    case 'videoMessage': return { ...base, tipo: 'video', texto: corta(v.caption), duracaoSeg: v.seconds || null };
    case 'documentMessage': return { ...base, tipo: 'documento', texto: corta(v.caption), arquivo: v.fileName || null };
    case 'documentWithCaptionMessage': return extrair({ message: v.message });
    case 'locationMessage': return { ...base, tipo: 'localizacao', texto: corta([v.name, v.address].filter(Boolean).join(' – ')), lat: v.degreesLatitude, lon: v.degreesLongitude };
    case 'reactionMessage': return { tipo: 'reacao', alvo: v.key?.id || null, texto: v.text || '' };
    case 'protocolMessage': {
      if (v.editedMessage) {
        const e = normalizeMessageContent(v.editedMessage);
        return { tipo: 'edicao', alvo: v.key?.id || null, texto: corta(e?.conversation || e?.extendedTextMessage?.text || e?.imageMessage?.caption || '') };
      }
      if (v.type === 0) return { tipo: 'apagada', alvo: v.key?.id || null };
      return null;
    }
    default: return null;   // figurinhas, chaves de criptografia, avisos do sistema
  }
}

/* ---------- fila de mídia (um arquivo por vez) ---------- */
let fila = Promise.resolve();
let naFila = 0;
function enfileirar(fn) {
  naFila++;
  fila = fila.then(fn).catch(e => console.error('[lf]', e)).finally(() => { naFila--; });
}

const baixar = (m, sock) => downloadMediaMessage(m, 'buffer', {}, { reuploadRequest: sock.updateMediaMessage, logger: console });

function processarAudio(m, sock, reg, enviar) {
  enfileirar(async () => {
    let transcricao = null, erro = null;
    try {
      if (reg.duracaoSeg && reg.duracaoSeg > config.audioMaxSeg) erro = `áudio com ${reg.duracaoSeg} s, acima do limite de ${config.audioMaxSeg} s`;
      else if (!config.groqKey) erro = 'GROQ_API_KEY não configurada';
      else {
        transcricao = await transcrever(await baixar(m, sock), reg.mimetype, undefined, { seg: reg.duracaoSeg });
        if (!transcricao) erro = 'transcrição vazia';
      }
    } catch (e) { erro = e.message || String(e); }
    const { mimetype, ...sem } = reg;
    gravar({ ...sem, transcricao, erro });
    console.log(`[lf] áudio de ${reg.autor}: ${erro ? 'ERRO ' + erro : transcricao}`);
    if (!config.lfResponderTranscricao) return;
    const texto = transcricao ? `🎙️ *${reg.autor}:* "${transcricao}"`
      : reg.duracaoSeg > config.audioMaxSeg ? `🎙️ Áudio longo demais (mais de ${Math.round(config.audioMaxSeg / 60)} min). Manda em partes, por favor.`
      : '🎙️ Não consegui entender esse áudio. Pode mandar de novo ou escrever?';
    try { await enviar({ para: estado.grupoId, texto, citar: m }); } catch (e) { console.error('[lf] falha ao responder:', e.message); }
  });
}

const EXT = { 'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp' };

function processarFoto(m, sock, reg) {
  enfileirar(async () => {
    const ms = Date.parse(reg.quando);
    const dia = diaLocal(ms);
    const nome = `${horaLocal(ms).slice(11).replace(':', '')}_${slug(reg.autor)}_${reg.id.replace(/[^A-Za-z0-9]/g, '').slice(0, 24)}.${EXT[reg.mimetype.split(';')[0]] || 'jpg'}`;
    const caminho = `${config.fotosPasta}/${dia}/${nome}`;
    const local = path.join(PASTA_FOTOS, dia, nome);
    let foto = null, fotoErro = null;
    try {
      if (reg.tamanho && reg.tamanho > config.fotosMaxMb * 1048576) throw new Error(`foto maior que ${config.fotosMaxMb} MB`);
      const buffer = await baixar(m, sock);
      fs.mkdirSync(path.dirname(local), { recursive: true });
      fs.writeFileSync(local, buffer);
      if (!github.ativo()) throw new Error('FOTOS_GITHUB_TOKEN não configurado: foto só guardada no computador');
      foto = await github.enviarFoto(caminho, buffer, `wapp-lf: foto de ${reg.autor} (${dia})`);
    } catch (e) {
      fotoErro = e.message || String(e);
      if (fs.existsSync(local) && github.ativo()) { estado.fotosPendentes.push({ id: reg.id, local, caminho, tentativas: 0 }); }
    }
    const { mimetype, tamanho, ...sem } = reg;
    gravar({ ...sem, foto, fotoArquivo: fs.existsSync(local) ? local : null, fotoErro });
    console.log(`[lf] foto de ${reg.autor}: ${foto || 'ERRO ' + fotoErro}`);
  });
}

/** Tenta de novo as fotos que não subiram (sem internet, GitHub fora etc.). */
export function reenviarFotos() {
  if (!github.ativo() || !estado.fotosPendentes.length) return;
  enfileirar(async () => {
    const restantes = [];
    for (const p of estado.fotosPendentes) {
      try {
        if (!fs.existsSync(p.local)) continue;
        const foto = await github.enviarFoto(p.caminho, fs.readFileSync(p.local), 'wapp-lf: reenvio de foto');
        gravar({ tipo: 'foto_enviada', alvo: p.id, foto });
        console.log(`[lf] foto reenviada: ${foto}`);
      } catch (e) {
        if (++p.tentativas < 50) restantes.push(p);
        else console.error(`[lf] desisti de enviar ${p.local}: ${e.message}`);
      }
    }
    estado.fotosPendentes = restantes; salvarEstado();
  });
}

/* ---------- leitura (com as correções aplicadas) ---------- */
/** Junta as linhas: aplica edições, apagadas, reações e fotos reenviadas às mensagens de origem. */
function montar(linhas) {
  const porId = new Map(), lista = [];
  for (const r of linhas) {
    if (['edicao', 'apagada', 'reacao', 'foto_enviada'].includes(r.tipo)) {
      const alvo = porId.get(r.alvo);
      if (alvo) {
        if (r.tipo === 'edicao') { alvo.textoOriginal ??= alvo.texto; alvo.texto = r.texto; alvo.editada = r.quando; }
        if (r.tipo === 'apagada') alvo.apagada = r.quando;
        if (r.tipo === 'reacao') (alvo.reacoes ||= []).push(`${r.autor}: ${r.texto || '(removida)'}`);
        if (r.tipo === 'foto_enviada') { alvo.foto = r.foto; delete alvo.fotoErro; }
      }
      if (r.tipo === 'foto_enviada') continue;      // só corrige a foto de origem; não vira mensagem
    }
    const c = { ...r };
    if (c.quando) c.quandoLocal = horaLocal(Date.parse(c.quando));
    delete c.participante; delete c.fromMe; delete c.registrado;
    porId.set(c.id, c); lista.push(c);
  }
  const pendPorMsg = new Map(pendencias.filter(p => p.msgId).map(p => [p.msgId, p.id]));
  for (const c of lista) if (c.respondendo && pendPorMsg.has(c.respondendo)) c.respondePendencia = pendPorMsg.get(c.respondendo);
  return lista;
}

/** Mensagens com seq maior que `desde` (padrão: as ainda não confirmadas), ou as de `ids`. */
export function lerMensagens({ desde, ids, limite = 200 } = {}) {
  const todas = montar(lerArquivo());
  let lista;
  if (ids?.length) { const q = new Set(ids.map(String)); lista = todas.filter(r => q.has(r.id) || q.has(String(r.seq))); }
  else { const corte = desde ?? estado.lidoAte; lista = todas.filter(r => r.seq > corte); }
  return {
    grupo: grupo(), lidoAte: estado.lidoAte, ultimoSeq: estado.ultimoSeq,
    midiaEmProcessamento: naFila, fotosAguardandoEnvio: estado.fotosPendentes.length,
    pendenciasAbertas: pendencias.filter(p => p.situacao === 'aberta').map(p => ({ id: p.id, tipo: p.tipo, os: p.os || null })),
    total: lista.length, mensagens: lista.slice(0, limite), maisMensagens: lista.length > limite
  };
}

/** Transcrição já feita de um áudio do grupo, pelo id (para o transcrever_audio não gastar de novo). */
export function transcricaoLF(id) {
  if (!id) return null;
  for (const r of lerArquivo()) if (r.id === id && r.transcricao) return r.transcricao;
  return null;
}

export function confirmarLeitura(ateSeq) {
  const n = Math.floor(Number(ateSeq));
  if (!Number.isFinite(n) || n < 0) throw new Error('Informe ate_seq, o seq da última mensagem já processada.');
  if (n > estado.ultimoSeq) throw new Error(`ate_seq (${n}) é maior que o último registro (${estado.ultimoSeq}).`);
  estado.lidoAte = Math.max(estado.lidoAte, n);
  salvarEstado();
  return { lidoAte: estado.lidoAte, ultimoSeq: estado.ultimoSeq };
}

/* ---------- pendências: perguntas e propostas no grupo ---------- */
function citacao(id) {
  const r = lerArquivo().find(x => x.id === id && x.tipo !== 'edicao');
  if (!r) throw new Error(`Mensagem ${id} não está no registro do grupo.`);
  const resumo = r.texto || r.transcricao || { imagem: '📷 Foto', audio: '🎙️ Áudio', video: '🎥 Vídeo', documento: '📄 ' + (r.arquivo || 'Documento') }[r.tipo] || 'Mensagem';
  return {
    key: { remoteJid: estado.grupoId, id: r.id, fromMe: !!r.fromMe, ...(r.participante ? { participant: r.participante } : {}) },
    message: { conversation: resumo.slice(0, 300) }
  };
}

function exigirGrupo() {
  if (!estado.grupoId) throw new Error(`O grupo "${config.grupoLF}" ainda não foi encontrado. Confira se o robô está no grupo e conectado.`);
}

const ICONE = { despesa: '💰 *Despesas*', mao_de_obra: '👷 *Mão de obra*', observacao: '📝 *Observações*', informacao: 'ℹ️ *Informações*', fotos: '📷 *Fotos*' };
const ORDEM = ['despesa', 'mao_de_obra', 'observacao', 'informacao', 'fotos'];

function textoProposta(p) {
  const linhas = [`📋 *Lançar na OS ${p.os}*${p.titulo ? ' – ' + p.titulo : ''}`, `_Proposta ${p.id}_`];
  let n = 0;
  for (const t of ORDEM) {
    const doTipo = p.itens.filter(i => i.tipo === t);
    if (!doTipo.length) continue;
    linhas.push('', ICONE[t]);
    for (const i of doTipo) linhas.push(`${++n}. ${i.texto}`);
  }
  linhas.push('', 'Responda *citando esta mensagem* com *OK* para lançar, ou com a correção.');
  return linhas.join('\n');
}

function nova(tipo, dados) {
  const p = { id: 'P' + estado.proximaPendencia++, tipo, situacao: 'aberta', criada: new Date().toISOString(), ...dados };
  salvarEstado();
  return p;
}

/** Pergunta no grupo citando uma mensagem (ex.: foto sem OS). */
export async function perguntar({ mensagens = [], texto }, enviar) {
  exigirGrupo();
  if (!mensagens.length) throw new Error('Informe em "mensagens" o id da mensagem a citar (e das demais ligadas à pergunta).');
  const citar = citacao(mensagens[0]);
  const p = nova('pergunta', { mensagens, pergunta: texto });
  const env = await enviar({ para: estado.grupoId, texto: `❓ ${texto}\n_Pergunta ${p.id} – responda citando esta mensagem._`, citar });
  p.msgId = env.id; pendencias.push(p); salvarPendencias();
  return { pendencia: p.id, enviada: env.id };
}

/** Publica no grupo uma proposta de lançamento numa OS e guarda o que deve ser lançado. */
export async function propor({ os, titulo, itens = [], mensagens = [], lancamento }, enviar) {
  exigirGrupo();
  if (!os) throw new Error('Informe o número da OS.');
  if (!itens.length) throw new Error('Informe os itens da proposta.');
  const p = nova('proposta', { os: String(os), titulo: titulo || '', itens, mensagens, lancamento: lancamento ?? null });
  p.texto = textoProposta(p);
  const env = await enviar({ para: estado.grupoId, texto: p.texto });
  p.msgId = env.id; pendencias.push(p); salvarPendencias();
  return { pendencia: p.id, enviada: env.id, texto: p.texto };
}

/** Responde no grupo citando uma mensagem, sem abrir pendência (ex.: pedido de informação, link, lista de OS). */
export async function responder({ mensagem, texto }, enviar) {
  exigirGrupo();
  const citar = citacao(mensagem);
  const env = await enviar({ para: estado.grupoId, texto, citar });
  fs.appendFileSync(ARQ_RESP, JSON.stringify({ quando: new Date().toISOString(), respondendo: mensagem, enviada: env.id, texto }) + '\n');
  return { enviada: env.id };
}

/** Pendências com as mensagens de origem e as respostas que citaram a pendência. */
export function listarPendencias({ situacao = 'abertas', id, limite = 50 } = {}) {
  const todas = montar(lerArquivo());
  const porId = new Map(todas.map(r => [r.id, r]));
  let lista = pendencias;
  if (id) lista = lista.filter(p => p.id === id);
  else if (situacao === 'abertas') lista = lista.filter(p => p.situacao === 'aberta');
  lista = lista.slice(-limite);
  return lista.map(p => ({
    ...p,
    origens: (p.mensagens || []).map(i => porId.get(i) || { id: i, erro: 'não encontrada no registro' }),
    respostas: todas.filter(r => p.msgId && r.respondendo === p.msgId)
  }));
}

/** Encerra uma pendência. Ao lançar, apaga do GitHub as fotos já guardadas no app. */
export async function concluir({ id, situacao, aviso, apagarFotos }, enviar) {
  const p = pendencias.find(x => x.id === id);
  if (!p) throw new Error(`Pendência ${id} não existe.`);
  if (p.situacao !== 'aberta') throw new Error(`Pendência ${id} já está "${p.situacao}".`);
  const r = { pendencia: id, situacao };
  if (aviso) {
    exigirGrupo();
    const citar = p.msgId ? { key: { remoteJid: estado.grupoId, id: p.msgId, fromMe: true }, message: { conversation: (p.texto || p.pergunta || '').slice(0, 300) } } : undefined;
    r.aviso = (await enviar({ para: estado.grupoId, texto: aviso, citar })).id;
  }
  if (apagarFotos ?? situacao === 'lancada') {
    const refs = new Set();
    const procurar = v => {
      if (typeof v === 'string') { const m = v.match(/^github:(.+)$/); if (m && m[1].startsWith(config.fotosPasta + '/')) refs.add(m[1]); }
      else if (v && typeof v === 'object') Object.values(v).forEach(procurar);
    };
    procurar(p.lancamento);
    for (const o of montar(lerArquivo()).filter(x => (p.mensagens || []).includes(x.id))) procurar(o.foto);
    r.fotosApagadas = []; r.fotosErro = [];
    if (refs.size && !github.ativo()) r.fotosErro.push('FOTOS_GITHUB_TOKEN não configurado: fotos não apagadas');
    else for (const c of refs) {
      try { await github.apagarFoto(c); r.fotosApagadas.push(c); } catch (e) { r.fotosErro.push(`${c}: ${e.message}`); }
    }
  }
  Object.assign(p, { situacao, concluida: new Date().toISOString() });
  salvarPendencias();
  return r;
}

/* ---------- limpeza ---------- */
/** Apaga do computador e do GitHub as fotos com mais de FOTOS_DIAS dias. */
export async function limpar() {
  const corte = diaLocal(Date.now() - config.fotosDias * 86400000);
  try {
    for (const d of fs.readdirSync(PASTA_FOTOS)) if (/^\d{4}-\d{2}-\d{2}$/.test(d) && d < corte) fs.rmSync(path.join(PASTA_FOTOS, d), { recursive: true, force: true });
  } catch {}
  if (!github.ativo()) return;
  try {
    for (const d of await github.listar(config.fotosPasta)) {
      if (d.tipo !== 'dir' || !/^\d{4}-\d{2}-\d{2}$/.test(d.nome) || d.nome >= corte) continue;
      for (const f of await github.listar(d.caminho)) if (f.tipo === 'file') await github.apagarFoto(f.caminho).catch(e => console.error('[lf] limpeza:', e.message));
      console.log(`[lf] fotos de ${d.nome} apagadas do GitHub`);
    }
  } catch (e) { console.error('[lf] limpeza do GitHub:', e.message); }
}

/* ---------- ligação com o socket ---------- */
let timers = false;
export function ouvir(sock, { enviar }) {
  if (!ativo()) return;
  sock.ev.on('messages.upsert', ({ messages = [] }) => {
    for (const m of messages) {
      try {
        const k = m.key || {};
        if (!estado.grupoId || k.remoteJid !== estado.grupoId || !k.id) continue;
        if (vistos.has(k.id)) continue;
        if (k.fromMe && foiEnviadaPeloScript(k.id)) continue;            // o próprio robô (perguntas e propostas)
        const ts = Number(m.messageTimestamp?.low ?? m.messageTimestamp ?? 0);
        if (ts && Date.now() / 1000 - ts > JANELA_SEG) continue;
        const conteudo = extrair(m);
        if (!conteudo) continue;
        vistos.add(k.id);
        const reg = {
          id: k.id, quando: new Date((ts || Date.now() / 1000) * 1000).toISOString(), ...autorDe(m, sock),
          participante: k.participant || null, fromMe: !!k.fromMe, ...conteudo
        };
        if (reg.tipo === 'audio') processarAudio(m, sock, reg, enviar);
        else if (reg.tipo === 'imagem') processarFoto(m, sock, reg);
        else gravar(reg);
      } catch (e) { console.error('[lf] mensagem ignorada:', e.message); }
    }
  });
  if (!timers) {
    timers = true;
    setInterval(reenviarFotos, 10 * 60 * 1000).unref();
    setTimeout(() => limpar().catch(() => {}), 60 * 1000).unref();
    setInterval(() => limpar().catch(() => {}), 12 * 60 * 60 * 1000).unref();
  }
  console.log(`[lf] ouvindo o grupo "${config.grupoLF}"${estado.grupoId ? ' (' + estado.grupoId + ')' : ' (id ainda não encontrado)'}` +
    `${config.groqKey ? '' : ' – sem GROQ_API_KEY: áudios só registrados'}${github.ativo() ? '' : ' – sem FOTOS_GITHUB_TOKEN: fotos só no computador'}`);
}
