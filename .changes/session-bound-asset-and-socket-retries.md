---
level: patch
modules: [stapel-audio-platform, stapel-image-compose, stapel-realtime]
---
The audio fetcher, the image loader's bearer interceptor and the realtime client ask for a refresh with the
credential of the attempt that failed (`RequestAuthenticator.refresh(SessionCredential)`), so a download, an image
or a socket started under one account is never retried or reopened under the next account's token: the refresh
answers `SessionEnded` and the call fails closed.
