package com.youtubesidepanel.youtube;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Talks to two completely different YouTube surfaces, for two completely different reasons.
 * <p>
 * <b>Resolving a channel to its currently-live video</b> ({@link #resolveLiveVideoId}) costs
 * zero quota and needs no API key at all: it's a plain HEAD-style fetch of
 * {@code youtube.com/<channel>/live}, which YouTube itself 301/302-redirects to
 * {@code /watch?v=<id>} whenever that channel is currently live, and serves as an ordinary
 * (non-redirecting) page otherwise. This is the same trick a number of other third-party
 * YouTube live-notification tools use specifically to avoid burning quota on the alternative -
 * {@code search.list}, which historically costs 100 units per call versus this being free. It
 * is unofficial and undocumented (YouTube does not publish this redirect as an API contract),
 * so it's a real reliability risk: YouTube could change this behavior with no notice, the same
 * caveat the sibling Kick plugin's README gives its own unofficial chatroom-id lookup.
 * <p>
 * <b>Everything else</b> - resolving that video's {@code liveChatId}, polling messages, sending
 * messages, and looking up the logged-in user's own channel name - goes through the real,
 * official YouTube Data API v3 (part of Google's REST API surface), which does cost quota and
 * does need credentials: an API key for the read-only calls ({@link #resolveLiveChatId},
 * {@link YouTubeChatClient}), and a user OAuth access token for the two calls that act as the
 * logged-in user ({@link #sendMessage}, {@link #fetchOwnChannelTitle}).
 */
public class YouTubeApiClient
{
	private static final String YOUTUBE_DATA_API = "https://www.googleapis.com/youtube/v3";
	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final Pattern WATCH_VIDEO_ID = Pattern.compile("[?&]v=([A-Za-z0-9_-]{6,})");

	private final HttpClient noRedirectClient = HttpClient.newBuilder()
		.connectTimeout(TIMEOUT)
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();
	private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
	private final Gson gson;

	/** {@code gson} should be RuneLite's shared, Guice-injected instance - never {@code new Gson()}. */
	public YouTubeApiClient(Gson gson)
	{
		this.gson = gson;
	}

	/**
	 * Result of {@link #resolveLiveVideoId}: either a video id (channel is live) or a
	 * human-readable reason it isn't, so the panel can show something more useful than a bare
	 * failure.
	 */
	public static final class LiveVideoResult
	{
		public final String videoId;
		public final String notLiveReason;

		private LiveVideoResult(String videoId, String notLiveReason)
		{
			this.videoId = videoId;
			this.notLiveReason = notLiveReason;
		}

		static LiveVideoResult live(String videoId)
		{
			return new LiveVideoResult(videoId, null);
		}

		static LiveVideoResult notLive(String reason)
		{
			return new LiveVideoResult(null, reason);
		}
	}

	/**
	 * See the class-level doc for how this works and why. {@code channelPathSegment} is a
	 * {@link YouTubeChannelName#normalize} result, e.g. {@code "@SomeHandle"} or
	 * {@code "channel/UCxxxx"}.
	 */
	public LiveVideoResult resolveLiveVideoId(String channelPathSegment)
	{
		try
		{
			HttpRequest request = HttpRequest.newBuilder(URI.create("https://www.youtube.com/" + channelPathSegment + "/live"))
				.header("User-Agent",
					"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
				.timeout(TIMEOUT)
				.GET()
				.build();
			HttpResponse<Void> response = noRedirectClient.send(request, HttpResponse.BodyHandlers.discarding());

			if (response.statusCode() == 404)
			{
				return LiveVideoResult.notLive("Couldn't find that YouTube channel");
			}

			if (response.statusCode() >= 300 && response.statusCode() < 400)
			{
				String location = response.headers().firstValue("location").orElse(null);
				if (location != null)
				{
					Matcher matcher = WATCH_VIDEO_ID.matcher(location);
					if (matcher.find())
					{
						return LiveVideoResult.live(matcher.group(1));
					}
				}
				// Redirected somewhere that isn't a /watch?v= URL - not a live broadcast.
				return LiveVideoResult.notLive("Channel isn't live right now");
			}

			// 200 with no redirect means YouTube served the channel's regular page instead of
			// bouncing to a broadcast - the channel isn't currently live.
			return LiveVideoResult.notLive("Channel isn't live right now");
		}
		catch (Exception e)
		{
			// Broad on purpose: callers run this on a background thread and treat this as
			// "couldn't resolve", never letting an unexpected response shape kill the thread.
			return LiveVideoResult.notLive("Couldn't reach YouTube - try again");
		}
	}

	/**
	 * Resolves a live video id to the {@code liveChatId} needed to read/send its chat, via the
	 * official {@code videos.list} endpoint. Returns {@code null} if the video isn't live or
	 * has live chat disabled, or on any failure.
	 */
	public String resolveLiveChatId(String apiKey, String videoId)
	{
		try
		{
			URI uri = URI.create(YOUTUBE_DATA_API + "/videos?part=liveStreamingDetails&id="
				+ urlEncode(videoId) + "&key=" + urlEncode(apiKey));
			HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build();
			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200)
			{
				return null;
			}

			JsonObject json = gson.fromJson(response.body(), JsonObject.class);
			JsonArray items = json.getAsJsonArray("items");
			if (items == null || items.size() == 0)
			{
				return null;
			}

			JsonObject video = items.get(0).getAsJsonObject();
			JsonObject details = video.getAsJsonObject("liveStreamingDetails");
			if (details == null || !details.has("activeLiveChatId"))
			{
				return null;
			}
			return details.get("activeLiveChatId").getAsString();
		}
		catch (Exception e)
		{
			return null;
		}
	}

	/** One page of {@link #fetchMessages}. */
	public static final class MessagePage
	{
		public final boolean ok;
		public final boolean chatEnded;
		public final java.util.List<YouTubeMessage> messages;
		public final String nextPageToken;
		public final long pollingIntervalMillis;

		private MessagePage(boolean ok, boolean chatEnded, java.util.List<YouTubeMessage> messages,
			String nextPageToken, long pollingIntervalMillis)
		{
			this.ok = ok;
			this.chatEnded = chatEnded;
			this.messages = messages;
			this.nextPageToken = nextPageToken;
			this.pollingIntervalMillis = pollingIntervalMillis;
		}

		static MessagePage failed()
		{
			return new MessagePage(false, false, java.util.Collections.emptyList(), null, 0);
		}

		static MessagePage ended()
		{
			return new MessagePage(true, true, java.util.Collections.emptyList(), null, 0);
		}
	}

	/**
	 * Fetches one page of {@code liveChatMessages.list} - the polling endpoint used to read
	 * chat (see the sibling {@link YouTubeChatClient}, which drives this in a loop).
	 * {@code pageToken} should be {@code null} for the first call, then each subsequent call's
	 * {@link MessagePage#nextPageToken}.
	 */
	public MessagePage fetchMessages(String apiKey, String liveChatId, String pageToken)
	{
		try
		{
			StringBuilder url = new StringBuilder(YOUTUBE_DATA_API)
				.append("/liveChat/messages?liveChatId=").append(urlEncode(liveChatId))
				.append("&part=snippet,authorDetails")
				.append("&key=").append(urlEncode(apiKey));
			if (pageToken != null && !pageToken.isEmpty())
			{
				url.append("&pageToken=").append(urlEncode(pageToken));
			}

			HttpRequest request = HttpRequest.newBuilder(URI.create(url.toString())).timeout(TIMEOUT).GET().build();
			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 404)
			{
				// liveChatId stops resolving once the broadcast ends.
				return MessagePage.ended();
			}
			if (response.statusCode() != 200)
			{
				return MessagePage.failed();
			}

			JsonObject json = gson.fromJson(response.body(), JsonObject.class);
			if (json.has("offlineAt") && !json.get("offlineAt").isJsonNull())
			{
				return MessagePage.ended();
			}

			java.util.List<YouTubeMessage> messages = new java.util.ArrayList<>();
			JsonArray items = json.getAsJsonArray("items");
			if (items != null)
			{
				for (com.google.gson.JsonElement element : items)
				{
					YouTubeMessage message = parseMessage(element.getAsJsonObject());
					if (message != null)
					{
						messages.add(message);
					}
				}
			}

			String nextPageToken = json.has("nextPageToken") ? json.get("nextPageToken").getAsString() : null;
			long pollingIntervalMillis = json.has("pollingIntervalMillis")
				? json.get("pollingIntervalMillis").getAsLong()
				: 5000L;

			return new MessagePage(true, false, messages, nextPageToken, pollingIntervalMillis);
		}
		catch (Exception e)
		{
			return MessagePage.failed();
		}
	}

	private YouTubeMessage parseMessage(JsonObject item)
	{
		JsonObject snippet = item.getAsJsonObject("snippet");
		JsonObject authorDetails = item.getAsJsonObject("authorDetails");
		if (snippet == null || authorDetails == null)
		{
			return null;
		}

		String text = snippet.has("displayMessage") ? snippet.get("displayMessage").getAsString() : null;
		if (text == null)
		{
			// Membership/Super Chat/Super Sticker events without a plain-text displayMessage -
			// left out of v1 rather than shown with an unverified event shape, same as the
			// sibling Kick plugin left sub/gift events out (see README).
			return null;
		}

		String authorName = authorDetails.has("displayName") ? authorDetails.get("displayName").getAsString() : null;
		if (authorName == null || authorName.isEmpty())
		{
			return null;
		}

		String authorChannelId = authorDetails.has("channelId") ? authorDetails.get("channelId").getAsString() : authorName;
		boolean isSpecial = snippet.has("type")
			&& !"textMessageEvent".equals(snippet.get("type").getAsString());

		long publishedAtMillis = System.currentTimeMillis();
		if (snippet.has("publishedAt"))
		{
			try
			{
				publishedAtMillis = java.time.Instant.parse(snippet.get("publishedAt").getAsString()).toEpochMilli();
			}
			catch (Exception ignored)
			{
				// Fall back to receipt time rather than dropping the message over a date parse quirk.
			}
		}

		return new YouTubeMessage(authorName, text, YouTubeChatClient.colorForAuthor(authorChannelId), publishedAtMillis, isSpecial);
	}

	/**
	 * Sends a message as the logged-in user via {@code liveChatMessages.insert}.
	 * {@code accessToken} must carry the {@code youtube.force-ssl} scope. Returns {@code true}
	 * on success.
	 */
	public boolean sendMessage(String accessToken, String liveChatId, String text)
	{
		try
		{
			JsonObject textMessageDetails = new JsonObject();
			textMessageDetails.addProperty("messageText", text);

			JsonObject snippet = new JsonObject();
			snippet.addProperty("liveChatId", liveChatId);
			snippet.addProperty("type", "textMessageEvent");
			snippet.add("textMessageDetails", textMessageDetails);

			JsonObject body = new JsonObject();
			body.add("snippet", snippet);

			HttpRequest request = HttpRequest.newBuilder(URI.create(YOUTUBE_DATA_API + "/liveChat/messages?part=snippet"))
				.header("Authorization", "Bearer " + accessToken)
				.header("Content-Type", "application/json")
				.timeout(TIMEOUT)
				.POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)))
				.build();
			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			return response.statusCode() >= 200 && response.statusCode() < 300;
		}
		catch (Exception e)
		{
			return false;
		}
	}

	/**
	 * Looks up the logged-in user's own channel display name via {@code channels.list?mine=true},
	 * both to show "Logged in as X" and as a cheap way to validate a stored access token is
	 * still good. Returns {@code null} if the token is invalid/expired/unreachable.
	 */
	public String fetchOwnChannelTitle(String accessToken)
	{
		try
		{
			HttpRequest request = HttpRequest.newBuilder(URI.create(YOUTUBE_DATA_API + "/channels?part=snippet&mine=true"))
				.header("Authorization", "Bearer " + accessToken)
				.timeout(TIMEOUT)
				.GET()
				.build();
			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200)
			{
				return null;
			}

			JsonObject json = gson.fromJson(response.body(), JsonObject.class);
			JsonArray items = json.getAsJsonArray("items");
			if (items == null || items.size() == 0)
			{
				return null;
			}
			JsonObject snippet = items.get(0).getAsJsonObject().getAsJsonObject("snippet");
			return snippet != null && snippet.has("title") ? snippet.get("title").getAsString() : null;
		}
		catch (Exception e)
		{
			return null;
		}
	}

	private static String urlEncode(String value)
	{
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}
}
