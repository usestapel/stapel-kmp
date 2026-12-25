---
level: minor
modules: [stapel-workspaces-ui]
---
Workspaces: a refused admission has its own state on `WorkspaceBlockedScreen`, with "Retry", instead of "no workspace".
The switcher of a single workspace can be hidden (`WorkspacesBrick(hideSingleSwitcher = true)`,
`WorkspaceSwitcher(hideSingle = true)`); off by default. Both are new defaulted last parameters (recompile).
