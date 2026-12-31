# stapel-workspaces — module map

- **Generated (do not edit):** `src/commonMain/generated/` — packages `stapel.workspaces.api`,
  `stapel.workspaces.api.model`, `stapel.workspaces.api.error`. Inputs: `contracts/workspaces/` (pin to
  stapel-workspaces 0.44.1, cache plan, ratchet; overlay: only `checks_proof`). Regenerate with
  `./gradlew :stapel-workspaces:stapelGenerate`; `stapelGenerateCheck` fails on any drift.
- **Seams:** the wire only through `WorkspacesApi`; the header only through `stapel-network`'s
  `WorkspaceHeaderPlugin` (this library binds its `ActiveWorkspace`); cached data per workspace only through
  `stapel-cache`'s `WorkspacePartitions` / `setWorkspace`.

## Hand-written (`src/commonMain/kotlin`)

| Package | What |
|---|---|
| `stapel.workspaces` | `StapelWorkspaces` façade (`active`, `list`, `access`, `changes`, `select`, `openFromLink`, `create`, `refresh`, `onLeave`); `DefaultWorkspaceRefusals`, `WorkspaceRefusalRule` |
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
- A move, in this order: reads wait, `onLeave` hooks run (requests still name the old workspace), the header
  names the new workspace, the data of the other workspaces is deleted, the new workspace's data opens, `active` and
  `changes` say so. An answer that was on its way for the old workspace is dropped.
- A move always ends in one workspace: requests, the cache and `active` agree. A hook or a wipe that fails is logged,
  and every later move and start wipes again; a workspace whose storage does not open is worked in without it; if the
  cache cannot be moved at all, no workspace is named and `active` is `Failed` (`refresh()` tries again).
- A request keeps the workspace it was made in through its retries (`stapel-network`).
- The last thing the person asked for wins: a slower, earlier pick is kept on the server and does not move the app
  away from a later link; an earlier link answers `LinkOutcome.Superseded`. A link that failed is not followed later.
- A list the server was asked for before a change made here (a pick, a new workspace, a link's look-up) decides nothing;
  it is asked for again. So is one given to another session: a guest who registers keeps the account id, and the
  guest's list, however new, is not the member's.
- Which error keys refuse a workspace is data: `DefaultWorkspaceRefusals`, the contract's own keys (a re-pin that drops
  one fails `GeneratedContractTest`), plus what the host adds.

  | Key | Outcome |
  |---|---|
  | `error.403.forbidden_workspace` to a read | `NotAdmitted` |
  | `error.403.forbidden_workspace` to an action | the list is read again and decides: an admin who asks for what only an owner may do gets the same key |
  | `error.403.membership_suspended` | `Suspended(reason)`; the workspace stays in `list` with the reason, although the server lists it no more |
  | `error.404.workspace_not_found`, the address naming the workspace | `NotFound` |

- A refusal counts when the request carried the active workspace, was made in this stay in it (not before a move, a
  `refresh()` or another sign-in) and its address names no other workspace: the workspace is marked and left for the next
  by the same order, or `None`. `SecondFactorRequired` keeps the app in it without data until `refresh()`; no default key
  has that outcome. A 401 changes nothing here.
- `me/access` says how a person stands with a workspace and is never taken for being let in: a member whose second factor
  the workspace still asks for reads as `Member` there while other calls refuse.
- A mark ends with `refresh()`, a pick, a link, or the workspace leaving the list.
- A sign-out and another account drop the workspace, the link and the data; `Undetermined` drops nothing.

## What the host overrides

- `accountWide`: bricks whose cached data belongs to the person (default: the sign-in and the profile).
- `refusals`: error keys of its own backend and what they mean (`WorkspaceRefusalRule`), e.g. a gate that asks for a second
  factor: `mapOf("error.403.…" to WorkspaceRefusalRule { if (it["reason"] == "…") WorkspaceRefusal.SecondFactorRequired else WorkspaceRefusal.NotAdmitted })`.
- `headerName`, `extraOrigins`: as in `workspaceHeaderModule`. An app that bound its own `ActiveWorkspace` removes it.

## Known limits

- The reasons of a suspension are not in the contract; `no_mfa` and `account_deactivated` have texts, others the general one.
- A session without an account id has its workspace and header, and nothing of it is cached.
- A request without the header is not neutral: the server takes the person's preferred workspace, then the default,
  then the only one. Requests made past the cache before the workspace is known carry none; wait for `active`.
- A header naming a workspace the person is not in is answered with an empty scope, not an error: the app sees empty
  lists until the list of workspaces is read again.
- Images carry no workspace header, and the image cache is cleared at the end of the session, not at a move.
- A move cuts off what goes through the cache. A direct call of a generated API and a `NetworkOnly` read finish and
  answer their caller, as the workspace they were made in.
- App-scoped entries and those of the `accountWide` bricks are the same in every workspace.
- An operation of several requests may span two workspaces when the person moves between them: each request is
  whole, the operation is not. Work that must stay in one runs under `CallWorkspace(id)`.
- A cold start opens in the workspace the device remembers. When the server's first answer names another, the app moves
  and the reset closes a page opened meanwhile, a deep-linked one included. There is no cheap fix: keeping the page
  would show it over another workspace's data, and waiting for the server would slow down every start and stop it
  offline. A link that says its workspace is safe: `openFromLink` pins it.
- A socket opened before a move is not reopened by this library: the screen that owns it closes with the reset.
- Members, invitations, roles, settings and the audit log: the operations are generated, nothing hand-written yet.
