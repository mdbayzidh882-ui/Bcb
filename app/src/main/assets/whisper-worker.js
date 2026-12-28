import { env, pipeline } from 'https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.7.5';

// Configure ONNX/Transformers runtime for reliable phone browser & WebView execution
// without requiring Cross-Origin-Opener-Policy / Cross-Origin-Embedder-Policy headers.
env.allowLocalModels = false;
env.useBrowserCache = true;
if (env.backends?.onnx?.wasm) {
  env.backends.onnx.wasm.numThreads = 1;
  env.backends.onnx.wasm.proxy = false;
}

const LANG_MAP = {
  bn: 'bengali',
  en: 'english',
  hi: 'hindi',
};

let asr = null;
let loadedSize = null;
let lastProgressAt = 0;

function reportProgress(p) {
  if (!p) return;
  const now = Date.now();
  if (p.status === 'progress') {
    if (now - lastProgressAt < 120 && p.progress < 100) return;
    lastProgressAt = now;
    const pct = Number.isFinite(p.progress) ? Math.min(100, Math.max(0, Math.round(p.progress))) : null;
    const fileName = typeof p.file === 'string' ? p.file.split('/').pop() : 'model';
    postMessage({
      type: 'progress',
      percent: pct,
      msg: pct !== null
        ? `মডেল ডাউনলোড হচ্ছে: ${fileName} (${pct}%)`
        : `মডেল ডাউনলোড হচ্ছে: ${fileName}...`,
    });
  } else if (p.status === 'initiate') {
    postMessage({ type: 'status', msg: 'মডেল প্রস্তুত করা হচ্ছে...' });
  } else if (p.status === 'done') {
    postMessage({ type: 'progress', percent: 100, msg: 'মডেল ফাইল লোড হয়েছে।' });
  }
}

async function createPipelineWithFallback(modelId) {
  const attempts = [
    { label: 'q8', dtype: 'q8' },
    { label: 'fp32/q4', dtype: { encoder_model: 'fp32', decoder_model_merged: 'q4' } },
    { label: 'q4', dtype: 'q4' },
  ];

  let lastError = null;
  for (const attempt of attempts) {
    try {
      return await pipeline('automatic-speech-recognition', modelId, {
        device: 'wasm',
        dtype: attempt.dtype,
        progress_callback: reportProgress,
      });
    } catch (err) {
      lastError = err;
      postMessage({
        type: 'status',
        msg: `বিকল্প ফরম্যাটে মডেল লোড করার চেষ্টা হচ্ছে (${attempt.label})...`,
      });
    }
  }
  throw lastError || new Error('মডেল লোড করা যায়নি');
}

function normalizeChunks(result, durationSec) {
  const rawChunks = Array.isArray(result?.chunks) ? result.chunks : [];
  const safeDuration = Number.isFinite(durationSec) && durationSec > 0 ? durationSec : 60;

  if (rawChunks.length === 0 && typeof result?.text === 'string' && result.text.trim()) {
    const words = result.text.trim().split(/\s+/).filter(Boolean);
    const step = safeDuration / Math.max(1, words.length);
    return words.map((t, i) => ({
      text: t,
      timestamp: [i * step, Math.min(safeDuration, (i + 1) * step)],
    }));
  }

  let prevEnd = 0;
  return rawChunks
    .filter((x) => x && typeof x.text === 'string' && x.text.trim().length > 0)
    .map((x) => {
      const ts0 = Array.isArray(x.timestamp) ? x.timestamp[0] : null;
      const ts1 = Array.isArray(x.timestamp) ? x.timestamp[1] : null;
      let start = Number.isFinite(ts0) && ts0 >= 0 ? ts0 : prevEnd;
      if (start > safeDuration) start = Math.max(0, safeDuration - 0.3);
      let end = Number.isFinite(ts1) && ts1 > start ? ts1 : start + 0.45;
      if (end > safeDuration + 0.5) end = safeDuration + 0.5;
      prevEnd = end;
      return { text: x.text.trim(), timestamp: [start, end] };
    });
}

self.onmessage = async ({ data }) => {
  const { audio, language, size, duration } = data || {};
  try {
    if (!(audio instanceof Float32Array) || audio.length === 0) {
      throw new Error('অডিও ডেটা খালি বা পড়া যায়নি');
    }

    const modelSize = ['tiny', 'base', 'small'].includes(size) ? size : 'base';
    const modelId = `onnx-community/whisper-${modelSize}_timestamped`;

    if (loadedSize !== modelSize || !asr) {
      if (asr && typeof asr.dispose === 'function') {
        try {
          await asr.dispose();
        } catch (_) {
          // Ignore disposal errors
        }
      }
      asr = null;
      loadedSize = null;
      postMessage({ type: 'status', msg: `Whisper ${modelSize} মডেল লোড হচ্ছে (প্রথমবার ইন্টারনেট লাগবে)...` });
      asr = await createPipelineWithFallback(modelId);
      loadedSize = modelSize;
    }

    postMessage({
      type: 'progress',
      percent: null,
      msg: 'কথা শোনা হচ্ছে... কয়েক মিনিট লাগতে পারে, স্ক্রিন চালু রাখুন।',
    });

    const langName = LANG_MAP[language] || 'bengali';
    const result = await asr(audio, {
      language: langName,
      task: 'transcribe',
      return_timestamps: 'word',
      chunk_length_s: 30,
      stride_length_s: 5,
    });

    const chunks = normalizeChunks(result, duration);
    postMessage({ type: 'done', chunks });
  } catch (err) {
    const message = err?.message || String(err || 'অজানা ত্রুটি');
    postMessage({ type: 'error', error: message });
  }
};
