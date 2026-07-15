package com.youtubesidepanel.youtube;

import java.awt.Color;

/**
 * Reads YouTube live chat by polling {@code liveChatMessages.list} on a background thread -
 * YouTube Live Streaming API's only realtime-ish delivery mechanism for a plain REST client.
 * A genuine server-push alternative ({@code liveChatMessages.streamList}) does exist, but it's
 * a gRPC method, not REST, and would require pulling in a gRPC/protobuf client stack - exactly
 * the kind of extra dependency this plugin (like both its Twitch/Kick siblings) deliberately
 * avoids in favor of {@code java.net.http.HttpClient} alone. So unlike either sibling plugin,
 * messages here arrive in server-paced batches on {@code pollingIntervalMillis}, not one at a
 * time in real time.
 * <p>
 * Anonymous and read-only by design, same as both siblings' read paths: this only ever uses an
 * API key, never a user's OAuth token. Sending goes through {@link YouTubeApiClient#sendMessage}
 * instead.
 */
public class YouTubeChatClient
{
	private static final long MIN_POLL_INTERVAL_MILLIS = 2000L;

	private final YouTubeChatListener listener;
	private final YouTubeApiClient apiClient;

	private volatile boolean stopRequested;
	private volatile Thread pollThread;

	public YouTubeChatClient(YouTubeChatListener listener, YouTubeApiClient apiClient)
	{
		this.listener = listener;
		this.apiClient = apiClient;
	}

	/**
	 * Starts polling {@code liveChatId} on a new background thread. {@code displayChannel} is
	 * only used for the {@link YouTubeChatListener#onConnected} callback, not the connection
	 * itself. Safe to call from the Swing EDT. Any previous poll is stopped first.
	 */
	public void connect(String apiKey, String liveChatId, String displayChannel)
	{
		disconnect();
		stopRequested = false;

		Thread thread = new Thread(() -> pollLoop(apiKey, liveChatId, displayChannel), "youtube-chat-poll");
		thread.setDaemon(true);
		pollThread = thread;
		thread.start();
	}

	public void disconnect()
	{
		stopRequested = true;
		Thread thread = pollThread;
		if (thread != null)
		{
			thread.interrupt();
			pollThread = null;
		}
	}

	private void pollLoop(String apiKey, String liveChatId, String displayChannel)
	{
		String pageToken = null;
		boolean announcedConnected = false;

		while (!stopRequested)
		{
			YouTubeApiClient.MessagePage page = apiClient.fetchMessages(apiKey, liveChatId, pageToken);

			if (stopRequested)
			{
				return;
			}

			if (!page.ok)
			{
				listener.onDisconnected("Lost connection to YouTube chat - try reconnecting");
				return;
			}
			if (page.chatEnded)
			{
				listener.onDisconnected("Stream has ended");
				return;
			}

			if (!announcedConnected)
			{
				announcedConnected = true;
				listener.onConnected(displayChannel);
			}

			for (YouTubeMessage message : page.messages)
			{
				listener.onMessage(message);
			}

			pageToken = page.nextPageToken;

			long sleepMillis = Math.max(page.pollingIntervalMillis, MIN_POLL_INTERVAL_MILLIS);
			try
			{
				Thread.sleep(sleepMillis);
			}
			catch (InterruptedException e)
			{
				return;
			}
		}
	}

	/**
	 * Derives a stable, reasonably distinct display color from an author's channel id - YouTube
	 * doesn't provide one (see {@link YouTubeMessage}'s class doc). Pinned to a fixed
	 * saturation/brightness so every generated color stays readable against this panel's dark
	 * background, the same constraint {@code ChatMessageRowPanel}'s default name color meets.
	 */
	static Color colorForAuthor(String authorChannelId)
	{
		int hash = authorChannelId == null ? 0 : authorChannelId.hashCode();
		float hue = (Math.abs(hash) % 360) / 360f;
		return Color.getHSBColor(hue, 0.55f, 0.95f);
	}
}
