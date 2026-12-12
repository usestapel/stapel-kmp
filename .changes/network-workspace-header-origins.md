---
level: minor
modules: [stapel-network]
---
Network: `WorkspaceHeaderPlugin(allowedOrigins)` limits the workspace header to the listed origins, and
`workspaceHeaderModule(extraOrigins)` builds the list from the environment's own endpoints, so the header is never
attached to a foreign host if an absolute URL reaches the pipeline.
