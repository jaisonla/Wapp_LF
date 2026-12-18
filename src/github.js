/* Envio e remoção de fotos num repositório do GitHub pela API de conteúdo (sem git instalado).
   O token precisa de "Contents: Read and write" no repositório das fotos (FOTOS_REPO).
   Por segurança, este módulo só escreve e apaga dentro da pasta FOTOS_PASTA. */
import { config } from './config.js';

const API = 'https://api.github.com';
const espera = ms => new Promise(r => setTimeout(r, ms));
const cabecalhos = () => ({
  authorization: `Bearer ${config.fotosToken}`,
  accept: 'application/vnd.github+json',
  'x-github-api-version': '2022-11-28',
  'user-agent': 'wapp-lf'
});
const caminhoApi = c => c.split('/').map(encodeURIComponent).join('/');

function dentroDaPasta(caminho) {
  const c = String(caminho || '').replace(/^github:/, '').replace(/^\/+/, '');
  if (!c.startsWith(config.fotosPasta + '/') || c.includes('..')) throw new Error(`Caminho fora da pasta ${config.fotosPasta}/: ${c}`);
  return c;
}

export const ativo = () => !!(config.fotosToken && config.fotosRepo);

async function pedir(metodo, caminho, corpo, { aceitar404 = false } = {}) {
  let ultimo;
  for (const atraso of [0, 3000, 10000]) {
    if (atraso) await espera(atraso);
    try {
      const r = await fetch(`${API}/repos/${config.fotosRepo}/contents/${caminhoApi(caminho)}${metodo === 'GET' ? `?ref=${encodeURIComponent(config.fotosBranch)}` : ''}`, {
        method: metodo, headers: { ...cabecalhos(), ...(corpo ? { 'content-type': 'application/json' } : {}) },
        body: corpo ? JSON.stringify(corpo) : undefined, signal: AbortSignal.timeout(60000)
      });
      if (r.ok) return r.status === 204 ? {} : await r.json();
      if (r.status === 404 && aceitar404) return null;
      const txt = (await r.text()).slice(0, 200);
      ultimo = new Error(`GitHub ${r.status}: ${txt}` + (r.status === 401 ? ' (token inválido ou expirado)' : r.status === 403 || r.status === 404 ? ` (o token precisa de escrita em ${config.fotosRepo})` : ''));
      // 409/422: conflito de sha (outro commit ao mesmo tempo) → tenta de novo; demais 4xx não adiantam
      if (r.status < 500 && ![409, 422, 429].includes(r.status)) break;
    } catch (e) { ultimo = e; }
  }
  throw ultimo;
}

/** Envia (ou substitui) um arquivo. Devolve a referência "github:caminho" que o app LF aceita. */
export async function enviarFoto(caminho, buffer, mensagem) {
  const c = dentroDaPasta(caminho);
  const atual = await pedir('GET', c, null, { aceitar404: true });
  await pedir('PUT', c, { message: mensagem || `wapp-lf: ${c}`, content: buffer.toString('base64'), branch: config.fotosBranch, ...(atual?.sha ? { sha: atual.sha } : {}) });
  return 'github:' + c;
}

/** Apaga um arquivo (se não existir, tudo bem). */
export async function apagarFoto(caminho) {
  const c = dentroDaPasta(caminho);
  const atual = await pedir('GET', c, null, { aceitar404: true });
  if (!atual?.sha) return false;
  await pedir('DELETE', c, { message: `wapp-lf: remove ${c}`, sha: atual.sha, branch: config.fotosBranch });
  return true;
}

/** Lista as subpastas e arquivos de uma pasta (dentro de FOTOS_PASTA). */
export async function listar(pasta) {
  const c = pasta === config.fotosPasta ? pasta : dentroDaPasta(pasta);
  const r = await pedir('GET', c, null, { aceitar404: true });
  return Array.isArray(r) ? r.map(x => ({ nome: x.name, caminho: x.path, tipo: x.type })) : [];
}
