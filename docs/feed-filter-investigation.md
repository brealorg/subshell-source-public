# Feed filter for likely throwaway authors: investigation

Status: research only, 2026-12-06. Nothing is implemented. Paths are relative to
`app/src/main/java/io/github/brealorg/subshell/` at `main` = `d2e319ec`.

## Request

A user asked to hide posts on r/all from likely rage-bait or throwaway accounts (hidden
profile, no comment history). The proposal has three layers:

1. A community, flair or keyword filter on r/all and r/popular.
2. Hide authors whose comment karma (optionally with account age) is below a threshold.
3. A strict mode that detects a hidden profile: comment karma > 0 but an empty comment
   listing.

## Summary

- **Layer 1 already exists.** `ContentFilters` filters words, communities, users,
  domains and flairs, and has community-scoped rules and a topic filter for ALL and
  POPULAR. A "N hidden by filters" row already exists. At most this layer needs a
  "only on r/all and r/popular" scope.
- **Layer 2 is confirmed and cheap.** One batch request answered all 24 authors of an
  r/all page with `comment_karma`, `link_karma` and `created_utc`. The cost is in the
  data model: the post model has no author id today.
- **Layer 3 works as a signal but is ambiguous.**
  - Comment karma is returned when the comment listing is empty, and the empty
    listing carries no flag.
  - So "karma > 0 but no comments" can be detected, at one request per author. It
    cannot tell a hidden profile from an author who deleted every comment.
- **The budget on Subshell's route is 10 000 requests per 600 s window**, seen in
  every answer of the probe.
- Deleted, suspended and shadowbanned authors did not occur in the sample (A6 open).

## Assumptions

Probe 2026-12-06, about 21:30–22:10, Pixel 11 (Android 18 Beta 1).

- The probe ran inside a dev1 debug build under its own OAuth sign-in (`oauth.reddit.com`, bearer token).
- It used the app's own `SubshellHttpClient`.
- The code was temporary and was never committed.
- 16 requests:
  - 1 × `/r/all/hot?limit=25`
  - 1 × `/api/user_data_by_account_ids` with the page's 24 distinct ids
  - `/user/<name>/about` and `/user/<name>/comments?limit=1` for the six authors with the lowest positive comment karma and for the owner's u/subshell_dev

Author names from r/all are not recorded here.

| # | Assumption | Result | Evidence |
|---|---|---|---|
| A1 | Comment karma is still returned for users with a hidden profile | **Confirmed (with the caveat in A4)** | Three of the six sampled authors had comment karma 910, 915 and 4 616, and an empty comments listing (`children=0`, `dist=0`, `after=null`). Both the batch and `about` returned their karma. All three also had `hide_from_robots=true`. |
| A2 | `/api/user_data_by_account_ids` takes many `t2_` ids in one call and returns `comment_karma` and `created_utc` | **Confirmed** | HTTP 200 for 24 ids, all 24 answered. Every entry has `comment_karma, created_utc, link_karma, name, profile_color, profile_img, profile_over_18`. The code already chunks at 100 (`RedditIdentityNetworkDataSource.kt:419`). The dev1 sign-in has the scopes the call needs. Per `docs/issue22-comment-author-avatars-v1.md` it needs `privatemessages`; a sign-in without it was not tried. |
| A3 | `author_fullname` is on every post in listing responses | **Confirmed for live authors** | 25 of 25 posts carried it. No `[deleted]` author was on the page. Subshell's post DTO does not read it today (`data/network/reddit/RedditListingDtos.kt:54-115`). |
| A4 | A hidden profile returns an empty `/user/<name>/comments` listing, with no flag that sets it apart from an inactive account | **Confirmed: no flag** | The empty listings have the same keys as the full ones (`after, before, children, dist, geo_filter, modhash`). `about` has the same 26 keys either way. `hide_from_robots` was true for all three empty listings, but also for u/subshell_dev, whose comment is visible. It is the "show up in search results" setting, so it is no hidden-profile flag. "Karma > 0, no comments" also fits an author who deleted every comment. |
| A5 | Which `X-Ratelimit-*` headers arrive and what the budget is | **Confirmed** | All three headers on every answer. `remaining` + `used` = 10 000 each time, `reset` counted down from 563 s: a window of 600 s. `used` went up by exactly 1 per probe call; the app's own Home load also ran during the probe. The same budget appears in a diagnostic report from 2026-12-05. |
| A6 | What deleted, suspended and shadowbanned authors return | **Not observed** | The batch answered every id, and no `[deleted]` author was on the page. To test this, known account names are needed. Design rule either way: an id the batch leaves out, or a non-200 `about`, is unknown, and the post is shown. |

## Observed distribution (one r/all page, 24 authors)

- Comment karma under 1 000: 3 authors (829, 910, 915).
- Post karma (`link_karma`) over 1M: 6 authors (the highest 15.3M).
- Account age: 1 under 90 days (62), 2 more under 180 days (110 and 162), 4 under a year.
- Empty comment listing despite karma > 0: 3 of the 6 checked.

This is one page, so it only says that every threshold in question removes a visible
share of r/all. It does not say how large.

## Where it would go in the code

**Fetch and paging.**

- Feed sources come from `enum FeedSource { HOME, POPULAR, ALL, SAVED }` (`ui/SubshellState.kt:274`), mapped to `RedditMainFeed` (`data/RepositoryPaging.kt:50-56`).
- Fetch chain:
  - `ReadingViewModel.refreshRedditFeed` / `appendRedditFeed` (`auth/ReadingViewModel.kt:534,547`)
  - `RedditFeedRequestCoordinator.update`
  - `RedditFeedUpdater.synchronize` (`data/auth/reddit/RedditBootstrapper.kt`, one mutex per account and feed)
  - `OfflineFirstPostFeedSynchronizer` (`data/sync/PostFeedSync.kt:69`)
  - `RedditListingNetworkDataSource.posts()` (`data/network/reddit/RedditListingNetworkDataSource.kt:50`, request at `:183-218`)
- Pages hold 25 posts (`LIVE02_FEED_PAGE_LIMIT`, `data/auth/AuthenticatedRedditBootstrap.kt:477`).
- Pages are written to the Room cache. The UI reads them back through `PostPagingState` (`ui/state/PostPagingState.kt:27`).

**Filtering today (UI layer, Home: `ui/screens/HomeScreen.kt:218-342`).**

The steps run in this order:

1. `selectLiveHomePosts`: hidden posts, hide-read posts, duplicates.
2. `filterMutedCommunityPosts`: muted communities.
3. `homeFiltersHide` (`ui/HomeFeedSelection.kt:90`): `ContentFilters.hides` (`ui/ContentFilters.kt:139`), plus the topic filter, which runs on ALL/POPULAR only.
4. `state.showsPost`: NSFW and removed posts.

`FilteredPostsSummaryRow` (`ui/components/FilteredPostsSummaryRow.kt`) shows "N hidden by filters" with Show/Hide. It is behind the `filteredPostsSummary` setting.

**Proposed insertion points.**

1. **Parse:**
   - Read `author_fullname` in `RedditPostDataDto`.
   - Carry it in a transient name → `t2_` map beside the page, as #22 does for comments.
   - Keep it off `Post`: the cache codec is positional, and changing it needs the owner's OK.
   - Consequence: pages read from the cache have no id until the next refresh, so their authors are unknown and their posts are shown (fail-open).
2. **Resolve:**
   - Do this right after a network page arrives for ALL/POPULAR (in or beside `RedditFeedUpdater`).
   - Batch the unknown ids through `userDataByAccountIds`, with a DTO extended by `comment_karma` and `created_utc`.
   - Store the facts in an author-facts cache.
   - The resolve runs before the page is visible: the list prefetches 6 items from the end (`ui/components/Common.kt:428-460`), so a new page usually lands off-screen.
3. **Filter:**
   - Add one predicate to the `homeFiltersHide` step, for ALL/POPULAR only.
   - It reads the facts map and lets bypassed posts through (see "Bypass" under Risks).
   - It adds to the existing hidden count, or to a second count on the same summary row.

## Paging when a filter empties a page

This already exists: `LiveFeedAutoAppendGovernor` / `ObserveLiveFeedAutoAppend` (`ui/FeedPaging.kt:208-337`).

- It fires when a page is filtered to empty or does not fill the screen.
- Two requests go out at once. After that the wait between requests grows 1 s, 2 s, 4 s, then stays at 8 s (`:398-399`).
- A page that adds visible posts resets the wait.
- It stops when there is no cursor, append is busy or failed, or the cursor repeats.
- **There is no hard cap.** A strict filter on r/all could keep it fetching every 8 s forever. The feature needs a cap: for example, stop after 5 pages in a row with no visible post and show "N posts hidden, Load more anyway". That cap would apply to the existing content filters too.

## Caching

- There is no per-account author cache with a TTL today.
- `cached_users` (`data/cache/SubshellCacheDatabase.kt:160`) is keyed by username only, has no TTL, and is cleared only by `clearRemoteCache`.
- The #22 avatar map is in memory only (`ui/state/IdentityMetadataState.kt:71`, max 2 000).
- Reusable pieces:
  - Room with an `account_stable_id` column, as the subscription and inbox tables have.
  - The `e3:` account-bound seal (`data/cache/CachePayloadSeal.kt:77-87`).
  - Removal at logout through `RoomSubshellCacheStore.removeAccount` (`:1706-1727`, called from `AuthConnectViewModel.forgetLoggedOutAccount`).
- Proposal: a new table `cached_author_facts(account_stable_id, author_id, comment_karma, created_utc, hidden_check, fetched_at)`, with a 24 h TTL and bounded in size.
- Author facts are public data, so a single shared table would also work. Per account is only needed if the owner wants it for consistency.
- A new table is a schema version bump. It is not a codec change.

## Timing and layout

- Items are keyed by `Post::id` (`ui/FeedPostItems.kt:64`). There is no `animateItem` in the app.
- When a post is hidden today it disappears without animation.
- If a post is removed after it was shown, everything below it jumps, or the post under the reader's eye moves.
- Recommendation: resolve at fetch time, and filter only with what is known when the page is shown.
  - An author still unknown at that point stays visible and is not removed later in that pass. The facts apply on the next refresh.
  - No visible post is removed, and no page is held back.
- Holding a page back until the check is done (with a timeout) is the alternative. It only adds delay when the reader has scrolled to the very end.

## Throttling

- There is no central budget object.
- `RedditReadDiagnostics.rateLimitIsLow()` (`data/diagnostics/RedditReadDiagnostics.kt:158`, fewer than 10 left until the reset) is one shared reading. Today only thread find in `PostScreen.kt:2983` consults it.
- Strict mode can use the same gate: skip when the budget is low and fail open.
- Requests should be cut off well before the gate, for example a maximum per page and per minute. A reading of fewer than 10 is too late for an optional feature.

## Follow-up from the thread: hide accounts with very high post karma

A reader asked whether the inverse also works: hide posts from accounts with over 1M
post karma. They had been told rate limits made it impossible.

- It is the same lookup as layer 2. The batch answer carries `link_karma` next to
  `comment_karma` (confirmed, A2), so an upper limit on post karma (or total karma) costs the
  same: at most 1 request per 25-post page, 0 when the authors are cached.
- What made it look impossible is one `/user/<name>/about` request per author: 25 per
  page. The batch endpoint takes up to 100 ids in one call.
- Design consequence: thresholds in both directions (minimum comment karma, maximum
  post karma) on the same author facts. No extra network cost.
- On the probed page 6 of 24 authors had over 1M post karma.

## Request cost per 25-post page

| Layer | Extra requests | Measured? |
|---|---|---|
| 1 (existing filters) | 0 | Yes, by code: they filter in the UI. |
| 2 (karma and age, both directions) | 0–1 (one batch of up to 25 ids; 0 when all are cached for 24 h) | Yes: 1 request for 24 ids, 1 unit of budget. |
| 3 (strict) | 1 per author who passes layer 2 and is not cached (24 on the probed page; the listing call with `limit=1` is enough) | Yes: 1 unit per call. |

Against 10 000 per 600 s, layers 2 and 3 together cost about 25 units per page. That
is no budget problem in normal reading. The cost of layer 3 is latency and the number of
calls, so a cap per page matters more.

## Risks and open questions

1. **Signal quality.**
   - Low comment karma, a young account or a hidden profile also describe new
     legitimate users, people who only post, and privacy-minded users.
   - This hides people, not behaviour. Reddit's "curate your profile" setting is a
     legitimate privacy choice.
   - Proposal: wording that does not judge ("Hide posts from new or low-karma
     accounts") and defaults that are lenient. Does the owner want layer 3 at all?
2. **Layer 3 is ambiguous.**
   - "Comment karma > 0, empty listing" is a hidden profile or an author who deleted
     everything.
   - Both may well be what the requester wants hidden, but the label must say what is
     checked ("no visible comments"), not claim a hidden profile.
3. **Scope** (A2). The batch worked with dev1's sign-in. If a sign-in lacks
   `privatemessages`, layer 2 does nothing, and the settings row must say so.
4. **Cached pages carry no author id**, so the filter cannot act on them until a refresh
   (fail-open). The alternative is a codec change.
5. **Bypass.**
   - Subscriptions: `joinedCommunityIds` locally (`ui/SubshellState.kt:1906`) and
     `RedditSubscriptionsUiState` (`data/account/ConnectAccountFlow.kt:160-176`).
   - Followed users: `followedUsernames` is null until read this run. That makes it
     unknown, so the post is shown.
   - Mods: `Post.moderatorPost` (`distinguished == "moderator"`).
   - **Admins: not parsed** (`distinguished == "admin"` is dropped at
     `RedditListingDtos.kt:591`). That is a small DTO and model addition with the same
     codec question.
6. **The auto-append loop has no cap** (see "Paging when a filter empties a page"). This
   should be fixed whatever is decided here.
7. **Material and Google guidance.** A Settings row with a switch and a slider is enough.
   A threshold slider with steps (karma 0/10/50/100, age 0/7/30/90 days) is standard M3.
   The hidden count reuses the existing summary row. No new pattern is needed.

## Still open

- A6: about and batch answers for a deleted, a suspended and a shadowbanned author. This
  needs known account names, about 6 requests. The design fails open in any case.
- A sign-in without `privatemessages`: does the batch refuse with 403? That decides the
  wording of the settings row.

## Suggested order and size

| Step | Content | Size |
|---|---|---|
| 0 | Probe: done 2026-12-06 (16 requests); A6 open | — |
| 1 | Cap for the auto-append loop on filtered-empty pages ("Load more anyway") | S |
| 2 | Scope for existing content filters to "r/all and r/popular" (if wanted) | S |
| 3 | `author_fullname` transient map + admin flag + batch DTO fields + `cached_author_facts` table (Room bump, logout removal, TTL) | M |
| 4 | Layer 2: setting (off by default), thresholds (minimum comment karma, account age, maximum post karma), predicate in `homeFiltersHide`, bypasses, summary count, en/nb/es-419 | M |
| 5 | Layer 3 strict: one capped request per author (`comments?limit=1`), budget gate, fail-open, honest label | M |

Steps 3–5 touch the cache schema and the network DTOs: ask the owner first.

## Outcome (FEEDFILTER01, 2026-12-06, owner "kjør på")

What was built differs from the order above, deliberately:

- **Step 1 not built.** A "Load more anyway" row breaks the owner's rule against tap-to-load
  rows (FEEDS01_SEAMLESS_VIEWPORT_FILL_V1). The loop ends when Reddit's listing ends (it
  stops giving a cursor after about 1 000 posts), at a growing delay of up to 8 s per page.
- **Step 2 not built.** The new filter is limited to All and Popular by design. The
  existing content filters keep applying everywhere.
- **Steps 3–5 built:**
  - Author facts are kept in memory (`accountfilter/AccountFilterFacts.kt`): public data,
    one day, at most 5 000 authors. There is no Room table and no cache-codec change.
  - The ids are read from the raw listing in `RedditListingNetworkDataSource.posts()` for
    `all`/`popular` before the page is stored, so a page is filtered before it is shown.
  - A cached page read after a restart has no facts, so its posts are shown until a
    refresh.
- Settings: Content filters › "Filter accounts in All and Popular", off by default, with:
  - minimum comment karma (Off/10/100/1 000, default 10)
  - minimum account age (Off/7/30/90/365 days, default 30)
  - maximum post karma (Off/100 000/1M/10M, default Off)
  - "Hide accounts with no visible comments" (off)
- The filter is stored as one key, `content_filter_authors`, and backed up. A backup
  without the key leaves the filter off.
- Hidden posts count in the existing "N hidden by filters" row.
- Never hidden: the reader's own posts, joined communities, followed people, moderator
  and admin posts, and authors with no facts.
- The no-visible-comments check has the same limits as before:
  - It runs only for authors who pass the other limits.
  - At most 6 run in parallel, and the whole check is abandoned after 4 s.
  - It is skipped while fewer than 500 requests remain in Reddit's window.

## Measured end result (Pixel 11, 2026-12-06/07, temporary logs never committed)

### Posts: 800 in All and 250 in Popular

Share of posts each setting hides:

| Setting | All | Popular |
|---|---|---|
| comment karma < 10 / 100 / 1 000 | 1.6 / 6.6 / 22.0 % | 0.8 / 4.0 / 17.2 % |
| account age < 7 / 30 / 90 / 365 days | 1.1 / 3.5 / 7.2 / 20.9 % | 0.4 / 2.4 / 4.0 / 19.6 % |
| post karma > 100k / 1M / 10M | 41.0 / 13.9 / 1.0 % | 42.4 / 18.8 / 2.0 % |
| defaults (10, 30 days) | 4.2 % | 2.8 % |
| defaults + 1M post karma | 18.1 % | 21.6 % |

Notes:

- About 47 % of posting accounts show no comments (a hidden profile). They are ordinary
  accounts: median comment karma 11 372, median age 1 161 days. One was checked in the
  app's own profile page: "Profile privacy may be enabled".
- FEEDFILTER02 therefore counts no visible comments only under 1 000 comment karma. That
  hides 8 % of posts alone and 11 % together with the defaults.
- The app's "N hidden" row matched the computed count twice: 10/10, and 144 against 145.
  The difference of one is a joined community.

### Comment sections: 1 465 comments in 12 Popular threads, 1 241 authors

- Facts were known for 96 % of the comments, from the comment-avatar lookup that already
  runs. No extra request was made.
- Commenters are more established than posters: median comment karma 38 170, median age
  2 286 days.
- Share of comments each setting would hide:

  | Setting | Share of comments |
  |---|---|
  | comment karma < 10 / 100 / 1 000 | 0.6 / 2.3 / 8.1 % |
  | account age < 30 / 90 / 365 days | 1.7 / 3.7 / 11.9 % |
  | post karma > 1M | 0.1 % |
  | defaults | 1.9 % |

- 1.1 % of comments had a deleted author.
- FEEDFILTER03 (owner 2026-12-07): "Also in comment sections" (off by default) folds such a
  comment with its replies in threads outside the reader's communities; the author of the
  post, moderators, followed people and the reader are never folded; a tap opens one for the
  visit. The page's authors are read in one request before the page is shown (1.5 s limit,
  unknown is shown) and each comment is decided once, when first shown, so nothing folds
  while read. The hidden-profile check is not used in comments (one request per author).

## FEEDFILTER04: loose ends (2026-12-07)

The owner asked for every open point after FEEDFILTER03 ("ta alle issuene"):

- **A post on screen is never hidden later** (`FEEDFILTER04_A_POST_ON_SCREEN_IS_NEVER_HIDDEN_LATER_V1`).
  Facts can arrive after a post was shown: the lookup for its page failed or ran out of time and
  the same author came back on a later page, or a fact expired after a day. `HomeScreen` keeps the
  ids of posts that were on screen per feed and filter setting; the account filter never takes one
  of them away. Comments were already decided once per visit (FEEDFILTER03).
- **Facts outlive a restart** (`FEEDFILTER04_AUTHOR_FACTS_OUTLIVE_A_RESTART_V1`). A feed read from the
  cache after a restart was shown unfiltered until a refresh. `AccountFactsStore` keeps the facts
  of the last day in `no_backup/account-facts-v1/facts`, sealed (place `file/account-facts`), read off
  the main thread when the filter is on; a plain, damaged or day-old file is empty. Device-local,
  never backed up (public data, but it says which feeds were read).
- **A failed lookup is in the diagnostic report** (`FEEDFILTER04_A_FAILED_AUTHOR_LOOKUP_IS_IN_THE_REPORT_V1`).
  `/api/user_data_by_account_ids` is undocumented; if it changes, the filter shows everything and
  looks like it works. `account_facts_failed` (surface feed/comments, reason timeout/http_N/transport/
  protocol, author count), at most once per ten minutes.
- **A slow lookup never holds a thread past its limit**: a hanging lookup returns the thread within
  1.5 s plus overhead, unfiltered (test). The feed's limit stays 3 s; neither was measured on a slow
  network.
- **A reply to the reader is never folded** (`FEEDFILTER04_A_REPLY_TO_THE_READER_IS_NEVER_FOLDED_V1`).
- **Admins in threads**: a comment Reddit marks `distinguished: admin` names its author an admin for
  the process (no cache codec change: `Comment` has no admin field).
- **The thread says how many are folded** (`FEEDFILTER04_THE_THREAD_SAYS_HOW_MANY_ARE_FOLDED_V1`), under
  the comment count; no tap-to-load row.
- **Scope wording**: the comment switch now says it applies in every thread outside the reader's
  communities wherever it was opened, and that replies to the reader stay open.
- Left as is: helper bots without a moderator flag are folded like any account under the limits
  (a bot list would be a guess); the folded row's TalkBack action reads "Expand comment" (tested).

## Code review of FEEDFILTER01-04 (2026-12-07, FEEDFILTERREVIEW01)

`/code-review high f343b28f..188628bb` before 1.0.12 found ten; all fixed, markers
`FEEDFILTERREVIEW01_*`:

- **What was shown outlives the screen** (`WHAT_WAS_SHOWN_OUTLIVES_THE_SCREEN_V1`): on a phone Home and a
  thread leave composition whenever something opens over them, so FEEDFILTER04's "never hidden later"
  and FEEDFILTER03's "decided once per visit" held only while the screen stayed. The seen post ids (per
  feed and filter, newest 8 feeds) and each visit's comment decisions (newest 16 visits) live in
  `AccountFilterFacts` for the process.
- **Every post of a Grid row is seen** (`EVERY_POST_OF_A_GRID_ROW_IS_SEEN_V1`): a row is keyed by its
  first post, so the other columns were never marked.
- **A comment on the reader's own post is a reply to the reader**
  (`A_REPLY_TO_THE_READERS_POST_IS_A_REPLY_TO_THE_READER_V1`): top-level comments had no parent author.
- **The reader's own branch is never folded** (`THE_READERS_OWN_BRANCH_IS_NEVER_FOLDED_V1`): a reader's
  answer to a filtered account, and replies to it, sat inside the folded branch.
- **An admin is never hidden whatever is known** (`AN_ADMIN_IS_NEVER_HIDDEN_WHATEVER_IS_KNOWN_V1`): the
  listing's `distinguished: admin` counted only for authors not yet known.
- **No karma is checked too** (`NO_KARMA_IS_CHECKED_TOO_V1`): 0 or negative comment karma skipped the
  hidden-profile check.
- Nits: a new reply under a folded comment opens its path and the row keeps the reason
  (`NEW_REPLIES_UNDER_A_FILTERED_COMMENT_SAY_WHY_V1`); the count is folded rows the reader can see
  (`THE_COUNT_IS_WHAT_THE_READER_SEES_V1`); the facts file is opened once (`THE_STORE_IS_OPENED_ONCE_V1`);
  a setting turned off opens a thread still on screen (`A_SETTING_TURNED_OFF_OPENS_THE_THREAD_V1`).
