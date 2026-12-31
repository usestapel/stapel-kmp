# stapel-codegen

Generates a brick's Kotlin API layer (models, `<Brick>Api` + client, operation specs, typed errors,
pagers, cache keys and invalidation) from its pinned backend contract. JVM only, KotlinPoet, never
published in v0. Design: ARCH-CODEGEN; runtime it targets: `substrate/stapel-wire`.

| Module | What |
|---|---|
| `tools/codegen/core` | contract parser → IR → emitters, pins, report, ratchet |
| `tools/codegen/cli` | `stapel.tools.codegen.cli.MainKt` (what `stapelGenerate` / `stapelGenerateCheck` run) |

## Inputs per brick: `contracts/<brick>/`

| File | Owner | What |
|---|---|---|
| `pin.json` | `pins sync` | repo, tag, commit (`rev-parse '<tag>^{commit}'`), version, and per vendored file its source path and sha256 |
| `schema.json`, `errors.json`, `flows.json`, `capabilities.json` | vendored bytes | the brick's committed contract at the pinned commit; `gen` refuses to run when a digest differs |
| `wire.json` | vendored bytes (optional) | the brick's socket contract: payload `$defs`, client/server frames, errors, close codes, sockets, `rest_differences` |
| `overlay.json` | reviewed by hand | interim corrections of the contract, each naming the source patch it stands in for (`fixes`) and its evidence (`source`): `errors` (status → codes), `auth` (`optional`/`none`), `verification`, `captcha`, `alias`, `exclude`. `checks_proof.operations` lists the operations that check something a person typed or presented (`OperationSpec.checksProof`), `checks_proof.not_proofs` those that look like one and are not, each with the reason |
| `cache.json` | reviewed by hand | cache plan (ruling R10): per operation `key`, `policy`, `persistence`, `scope`, `sensitive`, `invalidates`, `offline` — see `CachePlan.kt` |
| `ratchet.json` | `gen --update-ratchet` | allowed count per diagnostic code and the overlay entry budget; counts may only go down |

A pin bump is one commit: `pins sync`, vendored files, overlay entries the new contract makes
redundant removed (`E-OVERLAY-REDUNDANT` names them), regenerated sources, `gen --update-ratchet`. An overlay with `for_ref` is reviewed against the new
contract (new operations that check a proof go to `checks_proof`), then `for_ref` is set to the new commit:
until then `gen` stops with `W-OVERLAY-REVIEW`.

## Commands

```sh
./gradlew :tools:codegen:cli:installDist            # build/install/stapel-codegen/bin/stapel-codegen
stapel-codegen pins sync --brick auth --module stapel-auth --repo <clone> --repo-url <url> --tag v0.52.0 \
    --file schema.json=docs/schema.v2.json           # vendor + pin.json
stapel-codegen pins check --brick auth [--repo <clone>]
./gradlew :stapel-auth:stapelGenerate               # gen
./gradlew :stapel-auth:stapelGenerateCheck          # gen --check: regenerate in memory, byte-compare, exit 1 on drift
stapel-codegen inspect contracts/auth               # census + diagnostics, nothing written
stapel-codegen smoke --src <dir of brick clones>    # generate every contract found, report a table
```

## Parameter families

A query parameter whose name is a template (`f.<slug>`, `r.<slug>`) stands for any number of parameters.
It becomes one argument, `Map<String, List<String>>`, default `emptyMap()` (no default when the contract
requires it). The name is the words of the prefix, `By`, the words of the placeholder: `f.<slug>` →
`fBySlug`, `r.<slug>` → `rBySlug`. Each value is sent as its own `<prefix><key>=<value>` pair, several
values of a key as repeated pairs; an empty map or list sends nothing, and the template itself is never
sent. Keys and values are passed raw: the transport percent-encodes every query pair. The families are
part of the operation's cache key.

`E-PARAM-FAMILY`: a template that is not a query parameter, not a prefix followed by exactly one
placeholder, or whose schema is not a string (or an array of strings). `E-NAME-COLLISION`: the derived name
is already another argument.

## Socket contract (`wire.json`)

A brick that pins a `wire.json` also gets `<pkg>.api.wire` (`WireEmitter`): one `@Serializable`
`<Def>Payload` class per `$defs` entry, and `<Brick>Wire` with `ServerFrames` (constants, `all`,
`durable`, `signals`), `ClientFrames`, `Errors`, `CloseCodes` (`terminal`), `KickReasons`, `Sockets`
(a route or stream key without placeholders is a constant, one with placeholders a function:
`ws/chat/<uuid:conversation_id>` → `conversationPath(conversationId)`) and `restRenamed`. Property types:
`string` → `String` (`date-time` → `Instant`), `integer` → `Long`, `number` → `Double`, `boolean`,
`array` → `List`, an `object` without properties or with `additionalProperties: true` → `JsonObject`, a
local `$ref` → its payload class, a union of one schema and `null` → that type, nullable, array items that
are a union of several schemas → `JsonElement`;
required and not nullable has no default, nullable or optional is `T? = null`. The envelope and the
protocol frames' own payloads are referenced, not emitted (they are `stapel-realtime`'s). A brick without
`wire.json` gets nothing, and its output is byte-identical.

## Typed error params

`errors.json` entries carry `params` and, from stapel-core 0.99, `param_types` (`string`, `integer`,
`number`, `boolean`). Each param becomes a nullable property of the code's error class, typed from
`param_types` (`Int?`, `Double?`, `Boolean?`, `String?`); a param without a declared type stays
`String?`. A declared type outside that set, or a type for a name `params` does not list, is
`E-ERR-PARAM-TYPE`.

## Proofs

`OperationSpec.checksProof` keeps a transport from sending a password, a one-time code or a link's token twice. The contract has
no mark for it, so the overlay has one, and a new operation cannot slip by: one whose body (nested and form fields too), query, path
or header has a name with the word `code`, `password`, `otp`, `totp`, `token`, `passcode`, `pin`, `secret`, `credential`,
`signature` or `assertion`, whose path has a `{key}`, or that is a provider's `callback` or `acs`, must be in
`checks_proof.operations` or in `checks_proof.not_proofs` (`ProofNames.kt`). Undecided is `E-PROOF-UNDECIDED` in `gen` and
`module-gen`, that is for this repository; the Gradle plugin of an app warns (`W-PROOF-UNDECIDED`) unless the module sets
`failOnUndecidedProofs`. Not asked about: `captcha_token` (`CaptchaRequirement`), codes that name a thing (`country_code`), booleans,
and a body the contract does not describe. Mark what the server counts when refused or uses up; a signed address that can be opened
again and changes nothing is not a proof.

## Gates

Hard errors (`E-*`) stop generation: `E-UNION-AMBIGUOUS`, `E-MONEY-AS-DOUBLE`, `E-NAME-COLLISION`,
`E-ERR-UNKNOWN-CODE`, `E-ERR-PARAM-TYPE`, `E-PARAM-FAMILY`, `E-UNSUPPORTED-KEYWORD`, `E-OVERLAY-STALE`, `E-OVERLAY-REDUNDANT`, `E-CACHE-PLAN`,
`E-PIN-DIGEST`, `E-NAME-LOCK`, `E-PROOF-UNDECIDED` (see Proofs), `E-WIRE-UNSUPPORTED` (a `wire.json` shape the mapping above does not cover:
a union of two types on a property, a closed inline object with properties, an external `$ref` on a property), `E-WIRE-REF`
(a local `$ref` or a socket's frame that names nothing declared). Warnings (`W-*`, including the undocumented-element codes
`W-DOC-OPERATION|PARAM|TYPE|PROPERTY`) are counted in `codegen-report.json` and held by the ratchet:
no count above its baseline, a lower count must be committed as the new baseline, and an undocumented
element absent from the previous report fails the run (fix it in the brick's schema). Each gate has
an inversion fixture in `core/src/test`.
