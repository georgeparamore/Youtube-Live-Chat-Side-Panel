# YouTube Chat Side Panel (RuneLite plugin)

Shows YouTube live chat in a RuneLite side panel - Party-Hub style - sibling to the
[Twitch Chat Side Panel](https://github.com/georgeparamore/Runelite-Twitch-Chat-Side-Panel)
and [Kick Chat Side Panel](https://github.com/georgeparamore/runelite-kick-chat-side-panel)
plugins, but for [YouTube](https://youtube.com) instead.

It only ever connects to the single channel configured in the plugin's settings - there's
no free-text field or other way to switch to a different channel from the panel itself.

Unlike either sibling plugin, a channel only *has* live chat while it is actually
live-streaming right now - YouTube tears the chat down when the broadcast ends. Clicking
**Connect** while the channel isn't live shows that as the status instead of connecting to
anything.

Reading chat works with your own free YouTube API key and no login. Logging in with your
Google account additionally lets you send messages from the panel - click **Log in with
Google**.

## Using it

1. Get a free YouTube Data API v3 key from
   [Google Cloud Console](https://console.cloud.google.com/apis/credentials) (see "Getting a
   YouTube API key" below) and paste it into the plugin's **YouTube API key** setting.
2. Open the plugin's settings (gear icon in the plugin list) and set **YouTube channel** to
   whichever channel you want chat for - a handle (`@SomeChannel`), or you can paste the
   channel's full youtube.com URL straight from a browser and it's cleaned up automatically.
3. Open the plugin's side panel (toolbar icon) and click **Connect** while that channel is
   live - no login needed for this part. The feed shows a "Connected to channel" notice so
   it's always clear which channel you're actually looking at. If the channel isn't currently
   live, the status says so instead. The small external-link icon next to the channel name
   opens that channel's YouTube page in your browser.
4. To also send messages, click **Log in with Google** in the panel - it opens your system
   browser to Google's login/consent page. Once approved, a message box appears at the bottom
   of the panel.

If no channel is configured, the panel shows "No channel set" and the Connect button is
disabled until you set one.

Config options (gear icon in the plugin list):

- **YouTube channel** - the only channel this plugin will ever connect to. Accepts a handle
  or a pasted youtube.com URL.
- **YouTube API key** - your own key, required to read chat. See below for why this can't be
  a single key shared by every user the way the sibling plugins' credentials are.
- **Auto-connect on login** - connects automatically when the client starts (only takes
  effect if the channel happens to already be live).
- **Color usernames** - color each chatter's name (YouTube doesn't provide one the way
  Twitch/Kick do, so this plugin generates a stable color per channel id instead).
- **Show timestamps** - show `HH:mm` per message.
- **Message history** - how many messages to keep before older ones scroll off.

## Why this plugin needs your own API key, unlike its siblings

Both sibling plugins bake a single shared app credential into the plugin so every user gets
zero-setup anonymous reading. That doesn't work here: YouTube Data API v3 enforces a
**10,000-unit-per-day quota per Google Cloud project**, and reading chat means *continuously
polling* `liveChatMessages.list` for as long as the panel stays open - every open panel across
every user would draw against the same shared pool if this plugin baked in one key, and a
few hundred concurrent users polling every few seconds would exhaust a shared project's quota
almost immediately, breaking chat for everyone using the plugin at once.

Asking each user for their own key isolates each person's polling to their own project's own
quota - real setup friction (a few minutes in Google Cloud Console, once), but it's the only
architecture that doesn't put the plugin's core feature at the mercy of every other user's
usage. Google's default per-project quota is generous enough for one person watching one
stream; going through Google's audit/quota-extension process to raise a shared project's quota
was considered and rejected as a fix, since it still wouldn't scale with the plugin's own
user count the way a per-user key does.

### Getting a YouTube API key

1. Go to [Google Cloud Console](https://console.cloud.google.com/), create a project (or
   reuse one).
2. **APIs & Services → Library**, search for "YouTube Data API v3", enable it.
3. **APIs & Services → Credentials → Create Credentials → API key**. Copy it into the
   plugin's **YouTube API key** setting.
4. Optional but recommended: restrict the key to the YouTube Data API v3 in the key's
   settings, so it can't be used against other Google APIs if it ever leaks.

This key only needs to read public data - it never touches your Google account or anyone
else's, and isn't used for the login/send feature at all (that uses a separate OAuth flow,
below).

## The baked-in Google OAuth Client ID/Secret (login and sending)

Unlike the *reading* path above, **login and sending are still a single shared app
credential**, the same pattern the Kick plugin uses for its Client ID/Secret - because the
volume here is fundamentally different: one OAuth login and occasional `liveChatMessages.insert`
calls per user who chooses to send, not continuous per-second polling. Google's own guidance
for the "Desktop app" OAuth client type (and the RFC 8252 standard it cites) is explicit that
an installed app's client secret is "not treated as confidential" - it can't actually be kept
secret once it ships in an open-source plugin's public source, so Google's own installed-app
flow is designed around that assumption rather than pretending otherwise. This is the same
tradeoff the Kick plugin's README documents for its own baked-in secret.

**`YouTubeSidePanelPlugin.CLIENT_ID` / `CLIENT_SECRET` are currently placeholders** - filling
them in with a real credential pair requires going through Google Cloud Console's OAuth setup
by hand (this couldn't be done from within the sandboxed session that built this plugin, the
same way `console.cloud.google.com` couldn't be reached to verify exact quota-cost numbers -
see the class-level comment on those constants). Before this feature works, the plugin's
maintainer needs to:

1. In the same Google Cloud project as above (or a fresh one), go to **APIs & Services → OAuth
   consent screen** and configure it (app name, support email, and add the
   `https://www.googleapis.com/auth/youtube.force-ssl` scope).
2. **APIs & Services → Credentials → Create Credentials → OAuth client ID**, application type
   **Desktop app**.
3. Copy the generated Client ID and Client Secret into the two constants above.

**Known unresolved risk**: Google is generally stricter than Twitch or Kick about apps
requesting scopes like `youtube.force-ssl` (Google calls out sensitive/restricted scopes as
needing an app verification review before removing the "unverified app" warning shown to
users who aren't on a fixed test-user allowlist). Whether that review is actually required for
this plugin's scope and usage pattern - and what "unverified" would mean in practice for
end users clicking **Log in with Google** - is **not yet confirmed**; this needs to be checked
against Google Cloud Console's real OAuth consent screen flow, which this session couldn't
reach. Reading chat (the plugin's core feature) doesn't depend on this at all; only
login/sending would be affected.

## How it works

**Finding whether a channel is live, and which video**: costs zero API quota and needs no key
at all. `YouTubeApiClient.resolveLiveVideoId` fetches `youtube.com/<channel>/live` with
redirects disabled - YouTube 301/302-redirects that URL straight to `/watch?v=<id>` whenever
the channel is currently live, and serves an ordinary (non-redirecting) page otherwise. This
is the same trick a number of other third-party YouTube live-notification tools use
specifically to avoid the alternative, `search.list`, which is far more expensive quota-wise.
**This is unofficial and undocumented** (YouTube doesn't publish this redirect as a contract),
so it's a real reliability risk, not a hedge - the same category of caveat the sibling Kick
plugin's README gives its own unofficial chatroom-id lookup. If YouTube changes this behavior,
this plugin's "is this channel live" check breaks until updated.

**Chat feed - reading**: once a live video id is found, `videos.list` (official API, needs
the per-user API key) resolves it to a `liveChatId`. Reading itself is polling -
`liveChatMessages.list` on a loop (`YouTubeChatClient`), waiting the server-provided
`pollingIntervalMillis` between calls, following `nextPageToken` forward. **This is not a
choice made for simplicity**: a genuine push method,
[`liveChatMessages.streamList`](https://developers.google.com/youtube/v3/live/docs/liveChatMessages/streamList),
does exist, but it's a **gRPC** method, not REST - using it would mean pulling in a
gRPC/protobuf client stack, exactly the kind of extra dependency this plugin (like both
its siblings) avoids in favor of `java.net.http.HttpClient` alone. So unlike either sibling
plugin, messages here arrive in server-paced batches rather than one at a time in real time.

**Membership/Super Chat/Super Sticker messages**: `liveChatMessages.list` includes these, but
their `snippet` has no plain `displayMessage` field the way ordinary text messages do -
showing them accurately (donation amount, sticker name, etc.) without an unverified event
shape was left out of v1, same policy as the sibling Kick plugin leaving sub/gift events out.
Ordinary member/moderator/owner text messages still show normally, just without any badge
icon (see "What's deliberately not here" below).

**Login / sending**: uses OAuth 2.0's Authorization Code + PKCE flow (`YouTubeAuthService`) -
a short-lived local HTTP server on `http://127.0.0.1:17954` catches the redirect after you
approve the login in your system browser (opened automatically), the same loopback pattern
Kick's plugin uses on a different port. Sending goes through the official
`liveChatMessages.insert` endpoint, requiring the `youtube.force-ssl` scope. Google's access
tokens expire in about an hour - noticeably shorter-lived than either sibling plugin's tokens -
so this plugin actually uses the stored refresh token to get a new access token automatically,
both on startup and if a send fails mid-session, rather than just forcing a full re-login the
way the Kick plugin does on an invalid token.

**Whether a sent message echoes back over the read feed is unverified.** No local-echo code
exists here (unlike the Twitch plugin's), on the theory that a polled `liveChatMessages.list`
naturally includes every message in the chat including your own, the same way any other
viewer's client would see it - but this hasn't been confirmed against a real live stream. Flag
this the same way the Kick plugin's README originally did, until checked live.

**@ mentions**: typing "@" in the message field pops up a filtered list of recently-seen
chatters to complete from (arrow keys / Enter / Tab to pick, Escape to dismiss, or click one)
- see `MentionAutocomplete`. A message that mentions your own channel name (with or without
the "@", case-insensitive) is highlighted. Clicking any author's name in the feed starts a
reply to them by setting the message field to "@Author ".

## What's deliberately not here

- **No emote rendering.** RuneLite's Plugin Hub rejected exactly this for the Twitch plugin
  (see [Rejected or Rolled Back Features](https://github.com/runelite/runelite/wiki/Rejected-or-Rolled-Back-Features)) -
  distributing third-party emote/emoji images isn't allowed. Chat is plain text only.
- **No badge icons** (member badges, moderator/owner icons). Possible future addition, not a
  rejected one.
- **No Super Chat/Super Sticker amounts or sticker imagery**, and no membership gift/milestone
  events - their exact event shapes weren't verified against a live channel this session, left
  for a future update rather than shipped unverified, same policy as the Kick plugin's
  sub/gift events.
- **No YouTube branding/logo in the plugin's own UI or icon** - the sidebar icon is a plain
  red rounded rect with a white play triangle, not YouTube's actual brand mark, to stay clear
  of YouTube's Branding Guidelines (part of the YouTube API Services Terms of Service) without
  needing a case-by-case compliance read on exactly what's allowed.
