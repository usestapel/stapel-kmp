---
level: patch
modules: [stapel-auth-ui]
---
Auth: the sessions screen shows one "Refresh" under a pointer (the pull-to-refresh control), not two; under touch the screen's button stays. `AuthTestTags.SESSIONS_REFRESH` tags the button, so it is absent under a pointer.
