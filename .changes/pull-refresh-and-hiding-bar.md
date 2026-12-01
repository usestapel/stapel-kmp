---
level: minor
modules: [stapel-ui, stapel-ui-material3]
---
UI: one pull-to-refresh gesture for every skin (the content slides down, the refresh starts at the
threshold under the finger, a clamped spring settles it; `PullRefreshSlot`, `PullRefreshState`), and a
top bar the content pushes off the screen (`StapelPage(topBarBehavior = HideOnScroll)`,
`CollapsingBarState`, `Modifier.stapelCollapsingBar`). `PULL_REFRESH_THRESHOLD` is gone
(`PullRefreshDefaults.RefreshHeight`); the Material skin no longer uses `PullToRefreshBox`.
