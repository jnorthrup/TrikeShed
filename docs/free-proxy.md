# Free-proxy provider

`free-proxy` is one OpenAI Chat Completions model on `127.0.0.1`. It hosts `GET /v1/models` and `POST /v1/chat/completions`. No local API key is required. ModelMux gets upstream credentials from KeyMux; caller authorization is not forwarded. The models listing publishes an inline, SHA-256-bound models-metadata facts document. Text chat and tool-call envelopes use the same ModelMux path. Answer frames are buffered until an upstream completion succeeds, so failover cannot splice two replies. This is not upstream token streaming or an OpenAI Responses API.

## Airgapped instrument

From the checkout, build and run:

```sh
./gradlew compileKotlinJvm stageDaemonLib jvmProcessResources
java -cp 'build/classes/kotlin/jvm/main:build/processedResources/jvm/main:build/staging/lib/*' \
  borg.trikeshed.mux.MuxCli free-proxy --port 8787
```

With no catalogs, no upstream credentials are loaded. Three in-process ModelScript routes give HTTP 429, a delay beyond the attempt deadline, and a successful `fake: recovered` reply. On the first completion of a fresh process, `X-Free-Proxy-Statuses` reports `429,504,200` and `X-Free-Proxy-Attempt-Ms` gives the corresponding elapsed times. Cooldowns can shorten subsequent traces. `X-Free-Proxy-Mode: fake` marks those replies.

- Hermes: choose a custom Chat Completions provider at `http://127.0.0.1:8787/v1`, leave the API key blank, and select `free-proxy`.
- Pi: in `models.json`, add a provider under `providers` with `baseUrl` set to the same URL, `api` set to `openai-completions`, and `models` set to `[{"id":"free-proxy","name":"Free proxy","contextWindow":65536,"maxTokens":16384}]` for the fake lane. Change the limits to match the live listing when switching lanes. If a client insists on a nonempty `apiKey`, use a placeholder such as `unused`; the proxy ignores it.
- Other clients: send `free-proxy` to the same base URL without an Authorization header.

## Dispatch status and counters

Poll `GET /v1/free-proxy/status` in either mode while a completion is in progress. A `selected` or `switched` event is published before the proxy calls ModelMux. It names the provider and model, advertised context window and output cap when known, requested output tokens, and serialized request bytes (not a tokenizer count). A switch names the previous provider, model, and status. The response's `X-Free-Proxy-Request-Id` joins it to the recent events. Status does not retain prompts, replies, or keys.

The same endpoint reports the full admitted roster and exclusions, plus per-provider in-flight slots and peaks, outcome counts, attempt latency, rolling 60-second attempt and 429 counts, and ModelMux metering windows and observed remaining/reset values when available. These are local or upstream-reported observations, not inferred provider quota ceilings. Counters and the last 128 events are process-local. Streaming callers also receive live `[free-proxy]` selection and switch notes in `delta.reasoning_content`, never in answer text. Once SSE has started, a failure terminates with an error frame rather than a fake assistant answer.

Each provider starts with one local slot. `--provider-slots N` raises the local maximum (1–8), still capped by a smaller advertised request-concurrency limit. A busy provider does not block another fitting provider. If all eligible slots are busy, the request waits at most 750 ms across attempts; then it gets HTTP 503 with `Retry-After: 1`, not an upstream-quota 429. The listener accepts at most eight in-flight completions, leaving workers for status reads.

## Live catalogs

Append `--catalog openrouter=public --catalog nous=public --catalog opencode-zen=public --catalog kilocode=public` to fetch those providers' public `/models` listings at startup, without upstream credentials. Each catalog is opt-in; use `--catalog PROVIDER=/path/to/models.json` to use a trusted snapshot instead. Supplying any catalog switches to live mode. Catalogs are not refreshed while the process runs. Keep the listener local; it has no tunnel-side authentication policy.

- OpenRouter and Nous require original `:free` wire IDs and verified free pricing.
- OpenCode Zen admits `-free` IDs and `big-pickle` only when the catalog declares Chat Completions and exact zero text rates, including any cache rates. It does not send requests to the catalog's Responses or System One endpoints. KeyMux recognizes `OPENCODE_ZEN_API_KEY` and `OPENCODE_API_KEY`.
- Kilo Gateway admits `:free` IDs and `kilo-auto/free` only when the catalog marks them free and prices them at zero. This lane uses Kilo's anonymous free access, with no Authorization header sent to the pinned gateway; its IP quota still applies.

A free-looking ID is not pricing evidence. Native rows must declare zero input and output rates; every additional price dimension must be recognized and zero. If a row has `describedby`, its inline JSON, digest, and size must verify; the native fields cannot override invalid metadata. Explicit zero quotas and paid or unknown prices are not admitted. The SHA-256 check verifies bytes, not the truth or freshness of pricing.

KeyMux resolves upstream credentials; callers never send them to the proxy, and the launcher pins each provider's registry URL. The proxy filters declared quota walls and context/output fit (using a conservative input-byte budget, not a shared tokenizer), tries the smallest sufficient output cap first, and makes at most three cloud attempts. Recovery prefers a different eligible provider before trying a sibling model. A 429 temporarily benches that route; client request rejections stop the search. No live failure falls back to a paid model or returns a fake answer. Live quota windows and provider availability can still change between requests.

## Standby provider pools

Append `--spare-catalog opencode-zen=public --spare-catalog kilocode=public` to reserve independent provider pools behind the primary catalogs. The proxy makes up to two standby attempts after the eligible primary routes are exhausted or busy. List each provider in only one pool. KeyMux resolves the selected provider's credential; no local model process is required.

All live primary and standby models need a known context window of at least 256,000 tokens and verified zero pricing. Within each tier, known provider release dates (or catalog creation times) sort newest first; unknown dates sort last. Use `--exclude-model WIRE_ID` to blacklist an exact ID across all providers. An HTTP 200 with no text, refusal or tool calls is a failed attempt, not a completion. The proxy does not shorten a request to fit a standby model. If one public catalog cannot be fetched during startup, the proxy can start with other eligible catalogs; restart to discover again.
