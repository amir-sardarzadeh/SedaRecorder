// Stands in for OpenAI and Google so that transcripts can be tested without keys or costs, for the
// server the speech models come from, and for the microphone.
// Checks requests as strictly as the documentation describes them and prints one JSON line for each.
// Usage: node tools/mock-server.mjs <folder with google-key.json> [port] [folder with speech models]
// Microphone: curl "localhost:8765/play?f=<sound file>&loops=2" and curl localhost:8765/stop
import { createServer } from "node:http";
import { createPublicKey, verify } from "node:crypto";
import { createReadStream, readFileSync, readdirSync, writeFileSync, mkdirSync, statSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { basename, join } from "node:path";

const folder = process.argv[2];
const port = Number(process.argv[3] ?? 8765);
const account = JSON.parse(readFileSync(join(folder, "google-key.json"), "utf8"));
const publicKey = createPublicKey(account.private_key);
const uploads = join(folder, "uploads");
mkdirSync(uploads, { recursive: true });

const PIECES = ["سلام دوستان خوش امدید به برنامه", "امروز در باره ی [نامفهوم] صحبت میکنیم", "خیلی ممنون که گوش دادین"];
const jobs = new Map();
let heard = 0;
let busyAnswers = 1; // the first upload is told to slow down
let lostPolls = 1; // one poll gets a server error

const log = (entry) => console.log(JSON.stringify(entry));
const fail = (code, message, extra = {}, headers = {}) => ({ code, headers, body: { error: { message, ...extra } } });

async function openai(path, request, bytes) {
  const key = request.headers.authorization?.replace("Bearer ", "");
  if (key === "sk-broke") return fail(429, "No credit", { type: "insufficient_quota", code: "credit_balance_exhausted" });
  if (!key?.startsWith("sk-good")) return fail(401, "Incorrect API key provided", { code: "invalid_api_key" });

  if (path === "/v1/audio/transcriptions") {
    const form = await new Response(bytes, { headers: { "content-type": request.headers["content-type"] } }).formData();
    const file = form.get("file");
    const languages = form.getAll("languages[]");
    log({ call: "openai-speech", model: form.get("model"), languages, prompt: form.get("prompt"), file: file.name, type: file.type, size: file.size });
    if (form.get("model") !== "gpt-transcribe") return fail(400, "Unknown model");
    if (languages.includes("ku")) return fail(400, "Invalid value for 'languages[0]': unsupported language code 'ku'.");
    if (busyAnswers-- > 0) return fail(429, "Slow down", { type: "rate_limit_error", code: "slow_down" }, { "retry-after": "1" });
    writeFileSync(join(uploads, `openai-${file.name}`), Buffer.from(await file.arrayBuffer()));
    const number = Number(file.name.match(/\d+/)[0]);
    // About as much text as real speech gives: a sentence for every five seconds of 64 kbps sound.
    const sentences = Array.from({ length: Math.ceil(file.size / 40000) }, (_, i) => `${PIECES[i % 3]} ${number}-${i + 1}.`);
    return { code: 200, body: { text: sentences.join(" "), languages: [{ code: "fa" }] } };
  }
  if (path === "/v1/responses" && request.method === "POST") {
    const body = JSON.parse(bytes);
    const id = `resp_${jobs.size + 1}`;
    log({ call: "smooth", id, model: body.model, effort: body.reasoning?.effort, background: body.background, store: body.store, instructions: body.instructions.length, language: body.instructions.match(/recording is in ([^,]+)/)?.[1], input: body.input.length });
    if (body.model === "gpt-6.2-terra") return fail(400, "The requested model 'gpt-6.2-terra' does not exist.", { code: "model_not_found" });
    const work = (body.input.match(/<section>\n([\s\S]*)\n<\/section>/) ?? body.input.match(/<transcript>\n([\s\S]*)\n<\/transcript>/))[1];
    jobs.set(id, { polls: 0, model: body.model, text: body.model === "lazy" ? "خلاصه" : work.replaceAll("[نامفهوم]", "موسیقی کردی").replaceAll("امدید", "آمدید") });
    return { code: 200, body: { id, status: "queued", output: [], error: null } };
  }
  const [, id, action] = path.match(/^\/v1\/responses\/([^/]+)(\/cancel)?$/) ?? [];
  const job = jobs.get(id);
  if (!job) return fail(404, "Not found");
  if (action) {
    log({ call: "cancel", id });
    return { code: 200, body: { id, status: "cancelled", output: [] } };
  }
  if (lostPolls-- > 0) return fail(500, "Server error");
  const finished = ++job.polls >= (job.model === "slow" ? 1000 : 2);
  return { code: 200, body: finished
    ? { id, status: "completed", error: null, output: [{ type: "reasoning", summary: [] }, { type: "message", content: [{ type: "output_text", text: job.text }] }] }
    : { id, status: "in_progress", error: null, output: [] } };
}

function googleToken(bytes) {
  const form = new URLSearchParams(bytes.toString());
  const [header, claim, signature] = form.get("assertion").split(".");
  const claims = JSON.parse(Buffer.from(claim, "base64url"));
  const signed = verify("RSA-SHA256", Buffer.from(`${header}.${claim}`), publicKey, Buffer.from(signature, "base64url"));
  log({ call: "google-token", grant: form.get("grant_type"), signed, claims });
  if (!signed || claims.iss !== account.client_email) return { code: 400, body: { error: "invalid_grant", error_description: "Invalid JWT Signature." } };
  return { code: 200, body: { access_token: "ya29.mock", expires_in: 3599, token_type: "Bearer" } };
}

function googleSpeech(path, request, bytes) {
  if (request.headers.authorization !== "Bearer ya29.mock") return fail(401, "Request had invalid authentication credentials.");
  const body = JSON.parse(bytes);
  const sound = Buffer.from(body.content, "base64");
  const number = ++heard;
  writeFileSync(join(uploads, `google-${number}.mp3`), sound);
  log({ call: "google-speech", path, config: body.config, size: sound.length });
  return { code: 200, body: { results: [
    { alternatives: [{ transcript: `بەخێربێن بۆ بەرنامەکە ${number}` }], languageCode: "ckb-iq" },
    { alternatives: [{ transcript: "ئەمڕۆ باسی مۆسیقا دەکەین" }], languageCode: "ckb-iq" },
    {},
  ] } };
}

/** The sound being played into the microphone, and since when. Like real sound it goes on whether or not anyone records. */
let playing = null;
const decoded = new Map();

function samples(file, rate, channels) {
  const key = [file, rate, channels].join();
  if (!decoded.has(key)) decoded.set(key, execFileSync("ffmpeg", ["-v", "error", "-i", file, "-f", "f32le", "-ar", rate, "-ac", channels, "-"], { maxBuffer: 1 << 30 }));
  return decoded.get(key);
}

function microphone(query, response) {
  const rate = Number(query.get("rate")), channels = Number(query.get("channels"));
  log({ call: "mic", rate, channels });
  response.writeHead(200, { "content-type": "application/octet-stream" });
  const frame = channels * 4, started = performance.now();
  let sent = 0, source = null, position = 0;
  const timer = setInterval(() => {
    const due = Math.floor((performance.now() - started) / 1000 * rate);
    if (response.writableLength > rate * frame / 2) { position += due - sent; sent = due; return; } // nobody is listening
    const block = Buffer.alloc((due - sent) * frame);
    if (playing) {
      const sound = samples(playing.file, rate, channels), length = sound.length / frame;
      if (source !== playing) { source = playing; position = Math.max(0, Math.round((performance.now() - playing.since) / 1000 * rate) - (due - sent)); }
      for (let i = 0; i < due - sent; i++, position++) {
        const at = position - playing.delay * rate;
        if (at >= 0 && at < length * playing.loops) sound.copy(block, i * frame, at % length * frame, (at % length + 1) * frame);
      }
    }
    sent = due;
    response.write(block);
  }, 10);
  response.on("close", () => { clearInterval(timer); log({ call: "mic-closed", rate, channels, seconds: sent / rate }); });
}

function model(name, request, response) {
  const folder = process.argv[4];
  const path = folder && readdirSync(folder, { recursive: true }).map((file) => join(folder, file)).find((file) => basename(file) === name);
  if (!path) { response.writeHead(404); response.end(); return; }
  const size = statSync(path).size, from = Number(request.headers.range?.match(/^bytes=(\d+)-$/)?.[1] ?? 0);
  log({ call: "model", name, size, from });
  response.writeHead(from ? 206 : 200, { "content-length": size - from, "accept-ranges": "bytes", ...(from && { "content-range": `bytes ${from}-${size - 1}/${size}` }) });
  createReadStream(path, { start: from }).pipe(response);
}

createServer(async (request, response) => {
  const address = new URL(request.url, "http://localhost");
  if (address.pathname === "/mic") return microphone(address.searchParams, response);
  if (address.pathname.startsWith("/models/")) return model(basename(address.pathname), request, response);
  if (address.pathname === "/play") {
    const query = address.searchParams;
    const next = { file: query.get("f"), loops: Number(query.get("loops") ?? 1), delay: Number(query.get("delay") ?? 0) };
    try {
      for (const channels of [1, 2]) samples(next.file, 48000, channels);
    } catch {
      return response.end("cannot play this\n");
    }
    playing = { ...next, since: performance.now() };
  }
  if (address.pathname === "/stop") playing = null;
  if (address.pathname === "/play" || address.pathname === "/stop") return response.end("ok\n");
  const parts = [];
  for await (const part of request) parts.push(part);
  const bytes = Buffer.concat(parts);
  let answer;
  try {
    const [, service, path] = request.url.match(/^\/([^/]+)(.*)$/);
    if (service === "openai") answer = await openai(path, request, bytes);
    else if (service === "google-token") answer = googleToken(bytes);
    else if (service.startsWith("google-")) answer = googleSpeech(request.url, request, bytes);
    else answer = fail(404, "Not found");
  } catch (error) {
    log({ call: "mock-error", url: request.url, error: String(error) });
    answer = fail(400, String(error));
  }
  response.writeHead(answer.code, { "content-type": "application/json", ...answer.headers });
  response.end(JSON.stringify(answer.body));
}).listen(port, () => log({ listening: port }));
