/* Transcrição de áudio pela Groq (Whisper). O arquivo do WhatsApp (opus, poucos KB) vai direto, sem processar no aparelho. */
import { config } from './config.js';
import * as cota from './cotaGroq.js';

const URL_GROQ = 'https://api.groq.com/openai/v1/audio/transcriptions';
const espera = ms => new Promise(r => setTimeout(r, ms));

export async function transcrever(buffer, mimetype, prompt = 'Serviços de manutenção industrial e caldeiraria: ordem de serviço, OS, material, compra, reais, chapa, perfil, solda, eletrodo, disco de corte, andaime.', { seg } = {}) {
  if (!config.groqKey) throw new Error('GROQ_API_KEY não configurada');
  const cobrado = cota.segCobrados(seg, buffer?.length);
  cota.verificar(cobrado);                       // limite diário (GROQ_MINUTOS_DIA)
  let ultimoErro;
  for (const atraso of [0, 2000, 6000]) {
    if (atraso) await espera(atraso);
    try {
      const fd = new FormData();
      fd.append('file', new Blob([buffer], { type: (mimetype || 'audio/ogg').split(';')[0] }), 'audio.ogg');
      fd.append('model', config.groqModelo);
      fd.append('language', 'pt');
      fd.append('temperature', '0');
      fd.append('response_format', 'json');
      if (prompt) fd.append('prompt', prompt);
      const r = await fetch(URL_GROQ, { method: 'POST', headers: { Authorization: `Bearer ${config.groqKey}` }, body: fd, signal: AbortSignal.timeout(30000) });
      if (r.ok) { cota.registrar(cobrado); return String((await r.json()).text || '').trim(); }
      const corpo = (await r.text()).slice(0, 200);
      ultimoErro = new Error(`Groq ${r.status}: ${corpo}`);
      if (r.status < 500 && r.status !== 429) break;   // erro de chave ou de pedido: não adianta repetir
    } catch (e) { ultimoErro = e; }
  }
  throw ultimoErro;
}

