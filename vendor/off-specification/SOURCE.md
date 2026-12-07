# Vendored OFF worked examples

`examples/` is an unchanged copy of the worked examples `appendix-a`, `inspire-road-network`, `tree-vitality-orthoimagery` of the OFF specification
(Appendix A and the guides "Checking INSPIRE conformity of a road network" and "Selecting
orthoimagery for tree-vitality training data"). Do not edit it by hand: a defect is raised on the
specification repository, and the copy is updated only with `scripts/examples/sync_examples.py`.

| | |
|---|---|
| Repository | https://github.com/open-fitness-framework/off-specification.git |
| Commit | `6caf96d88144d33ad4200ed0685f06462a8c3778` |
| Path | `spec/0.3/examples/` (`appendix-a`, `inspire-road-network`, `tree-vitality-orthoimagery`) |
| Commit date | 2026-11-29 |
| Synced | 2026-12-07 |

`SHA256SUMS` lists the SHA-256 of every file of `examples/`; the tests compare the copy with it and
with the digests in each example's `artifacts.json`.

## License

The specification repository licenses its code components under the Apache License 2.0:
"Examples, JSON Schemas, JSON-LD contexts, test vectors and conformance tests are licensed under the
Apache License 2.0" (README of the repository, section "License"). The vendored examples keep this
license; its text is in `LICENSE` next to this note. Copyright the authors of the OFF
specification.

## Test keys

`examples/*/src/keys/TEST-ONLY-*.private.jwk.json` are private keys the specification publishes
for testing only. They are not secret and carry no authority. They are the only private keys in
this repository. The signed reports are not committed (`.gitignore`): the example environment and
the tests sign the credentials when they load them (ES256, deterministic signatures as in RFC 6979),
which gives exactly the bytes whose digests the examples pin.
