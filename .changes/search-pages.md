---
level: patch
modules: [stapel-search, stapel-search-ui, stapel-listings-ui]
---
Search: pages for an app that types on a page of its own. `SearchStart` is that page: the keyboard is up at once, recent searches the host keeps, suggestions with categories and words apart. `SearchBoard` is its results: a button with the text, the filters used most in one row, the place, a heading with the number found, every applied filter with the button that takes it off, and an empty result that names what to loosen, the place first. Back undoes what was applied one step at a time. `SearchFieldButton` is the field of a host's own page. `SearchPlaces`, provided with `LocalSearchPlaces`, lets a person choose a city or a district with a distance around it, or the city the device is in; each reason for no answer has its own sentence. Listings: the path of `ListingShowcase` wraps instead of running out of the page. Nothing changes for an app that uses none of these.
