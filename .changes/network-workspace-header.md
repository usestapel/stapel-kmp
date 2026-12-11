---
level: minor
modules: [stapel-network]
---
Network: opt-in workspace selection. `ActiveWorkspace` (a provider the app binds), `WorkspaceHeaderPlugin` and
`workspaceHeaderModule(headerName = "X-Workspace-Id")` set the header on every request from the provider,
read per request, never over a header the call set itself; no selection sends no header. Off unless the
module is installed. Additive.
