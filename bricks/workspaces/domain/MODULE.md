# stapel-workspaces — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.workspaces.api`,
  `stapel.workspaces.api.model`, `stapel.workspaces.api.error`. Inputs: `contracts/workspaces/` (pin to
  stapel-workspaces 0.44.0, cache plan, ratchet; no overlay). Regenerate with
  `./gradlew :stapel-workspaces:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `WorkspacesApi`; the header only through `stapel-network`'s
  `WorkspaceHeaderPlugin` (this library binds its `ActiveWorkspace`); cached data per workspace only through
  `stapel-cache`'s `WorkspacePartitions` / `setWorkspace`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.workspaces` | `StapelWorkspaces` façade (`active`, `list`, `access`, `changes`, `select`, `openFromLink`, `create`, `refresh`, `onLeave`) |
| `stapel.workspaces.model` | `Workspace`, `WorkspaceList`, `ActiveWorkspaceState`, `WorkspaceAccess`, `WorkspaceChange`, `LinkOutcome`; DTOs never reach screens |
| `stapel.workspaces.error` | `WorkspacesError` |
| `stapel.workspaces.presentation` | `WorkspacesPresenter` |
| `stapel.workspaces.di` | `workspacesModule()` (the only Koin import) |
| `stapel.workspaces.internal` | the engine, the wire side (header source, refusal reader), DTO mapping |

## Invariants (each has a test)

- Order: a link of this window, the workspace being worked in, the server's choice, the installation's
  default, the oldest (then by id). A held list opens the app; the first answer of the server settles it, later
  ones do not move the person.
- A pick is written to the server first; a refused write changes nothing. A link never writes.
- A move, in this order: reads wait, the header names the new workspace, `onLeave` hooks run, the data of the
  other workspaces is deleted, the new workspace's data opens, `active` and `changes` say so. An answer that was on its
  way for the old workspace is dropped.
- 403 `error.403.space_not_admitted`, or a 404 to a request whose address names the workspace, counts only for
  the active workspace: it is marked and left for the next by the same order, or `None`. With the reason
  `second_factor_required` the app stays in it without data (`SecondFactorRequired`) until `refresh()`. A 401
  changes nothing here.
- A mark ends with `refresh()`, a pick, a link, or the workspace leaving the list.
- A sign-out and another account drop the workspace, the link and the data; `Undetermined` drops nothing.

## What the host overrides

- `accountWide`: bricks whose cached data belongs to the person (default: the sign-in and the profile).
- `headerName`, `extraOrigins`: as in `workspaceHeaderModule`. An app that bound its own `ActiveWorkspace` removes it.

## Known limits

- `storage_used_bytes` and `storage_limit_bytes` are 32-bit in the contract. A workspace over 2 GiB (the
  backend's default limit is) does not decode, and the list ends in `Failed`. Needs `format: int64` in the
  backend's schema; `GeneratedContractTest` holds the gap.
- The contract names no error key for a workspace that refuses; the key and its `reason` are read by name.
- A session without an account id has its workspace and header, and nothing of it is cached.
- A request made past the cache before the workspace is known carries no header; wait for `active`.
- A socket opened before a move is not reopened by this library: the screen that owns it closes with the reset.
- Members, invitations, roles, settings and the audit log: the operations are generated, nothing hand-written yet.
