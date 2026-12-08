# Model metadata schemas (vendored)

Byte-exact copies from `0xCopy/models-metadata` @ `0a10743` (`schemas/`):

- `facts.v0.json` — the facts document a host publishes per model
- `listing.v0.json` — the `/models` listing item carrying `describedby`
- `benchmarks.v0.json` — benchmark observations

The Kotlin client that reads them is
`borg.trikeshed.modelmetadata.ModelMetadataCheck` (contract C1–C5 in the
source repo's `integrations/CONTRACT.md`). When the upstream schemas move,
re-copy these three files in the same change and re-run
`ModelMetadataCheckTest`.
