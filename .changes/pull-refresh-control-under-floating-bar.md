---
level: patch
modules: [stapel-ui]
---
UI: under a floating top bar the pointer refresh control of `PullRefreshSlot` sits below the bar instead
of being hidden behind it, and the content below no longer keeps the bar's room a second time. The refresh
spinner is drawn below a floating bar too. Under a `StapelPage`'s hiding bar the control is the bar's last
row: it is visible at rest and hides and returns with the bar.

A hiding bar that changes height while it snaps (that row leaving as a refresh starts) now ends its snap.
