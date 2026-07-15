package com.youtubesidepanel;

import com.google.gson.Gson;
import com.google.inject.Provides;
import com.youtubesidepanel.youtube.YouTubeApiClient;
import com.youtubesidepanel.youtube.YouTubeAuthService;
import com.youtubesidepanel.youtube.YouTubeChannelName;
import com.youtubesidepanel.youtube.YouTubeChatClient;
import com.youtubesidepanel.youtube.YouTubeChatListener;
import com.youtubesidepanel.youtube.YouTubeMessage;
import com.youtubesidepanel.ui.YouTubePanelIcon;
import com.youtubesidepanel.ui.YouTubeSidePanel;
import java.awt.image.BufferedImage;
import javax.inject.Inject;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;

/**
 * Shows YouTube live chat in a RuneLite side panel, Party-Hub style, sibling to the Twitch
 * Chat Side Panel and Kick Chat Side Panel plugins. Only ever connects to the single channel
 * set in this plugin's config - there's no in-panel way to switch to a different channel at
 * runtime. Reading chat works with a free per-user YouTube API key and no login; logging in
 * with Google (OAuth Authorization Code + PKCE) additionally unlocks sending messages.
 * <p>
 * See the README for why this looks architecturally different from both sibling plugins:
 * YouTube Live Streaming API's only realtime delivery mechanism for a plain REST client is
 * polling ({@code liveChatMessages.list}), not a push feed like Twitch's IRC gateway or Kick's
 * Pusher channel - and unlike either sibling's free anonymous read path, reading here needs an
 * API key. Baking one shared key into the plugin (the pattern both siblings use) would put
 * every user's polling against the same 10,000-unit/day Google Cloud project quota, so this
 * plugin instead asks each user for their own free API key ({@link YouTubeSidePanelConfig#apiKey}).
 */
@PluginDescriptor(
	name = "YouTube Chat Side Panel",
	description = "Shows your YouTube channel's live chat in a side panel",
	tags = {"youtube", "chat", "stream", "panel"}
)
public class YouTubeSidePanelPlugin extends Plugin implements YouTubeChatListener
{
	private static final String CONFIG_GROUP = "youtubesidepanel";

	// A Google Cloud OAuth "Desktop app" client's credentials - baked in the same way the
	// sibling Kick plugin's Client ID/Secret are, on the strength of Google's own guidance
	// that an installed app's client secret is "not treated as confidential" (see
	// YouTubeAuthService's class doc). These are placeholders: the plugin's maintainer needs
	// to create a real OAuth "Desktop app" client in Google Cloud Console (enable the YouTube
	// Data API v3, add the youtube.force-ssl scope, set the OAuth consent screen up) and fill
	// them in before this login/send feature will work - see the README. Reading chat (the
	// core feature) works with zero setup from these constants; only login/sending needs them.
	private static final String CLIENT_ID = "YOUR_GOOGLE_OAUTH_CLIENT_ID.apps.googleusercontent.com";
	private static final String CLIENT_SECRET = "YOUR_GOOGLE_OAUTH_CLIENT_SECRET";

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private YouTubeSidePanelConfig config;

	@Inject
	private ConfigManager configManager;

	@Inject
	private Gson gson;

	private YouTubeSidePanel panel;
	private NavigationButton navButton;
	private YouTubeChatClient chatClient;
	private YouTubeApiClient apiClient;
	private YouTubeAuthService authService;

	private volatile String currentLiveChatId;

	@Provides
	YouTubeSidePanelConfig getConfig(final ConfigManager configManager)
	{
		return configManager.getConfig(YouTubeSidePanelConfig.class);
	}

	@Override
	protected void startUp()
	{
		apiClient = new YouTubeApiClient(gson);
		chatClient = new YouTubeChatClient(this, apiClient);
		authService = new YouTubeAuthService(gson);

		panel = new YouTubeSidePanel(new YouTubeSidePanel.Handlers()
		{
			@Override
			public void onConnectClicked()
			{
				connectToChannel();
			}

			@Override
			public void onDisconnectClicked()
			{
				chatClient.disconnect();
				currentLiveChatId = null;
				panel.setConnected(false);
				panel.setStatus("Not connected", false);
			}

			@Override
			public void onLoginClicked()
			{
				startLogin();
			}

			@Override
			public void onCancelLoginClicked()
			{
				authService.cancel();
			}

			@Override
			public void onLogoutClicked()
			{
				clearLogin();
				panel.showLoginPrompt();
			}

			@Override
			public void onSendMessage(String text)
			{
				sendMessage(text);
			}
		}, YouTubeChannelName.normalize(config.channel()));

		BufferedImage icon = YouTubePanelIcon.create();

		navButton = NavigationButton.builder()
			.tooltip("YouTube Chat")
			.icon(icon)
			.priority(6)
			.panel(panel)
			.build();

		clientToolbar.addNavigation(navButton);

		restoreLoginState();

		if (config.autoConnect() && !YouTubeChannelName.normalize(config.channel()).isEmpty())
		{
			connectToChannel();
		}
	}

	@Override
	protected void shutDown()
	{
		authService.cancel();
		if (chatClient != null)
		{
			chatClient.disconnect();
		}
		if (navButton != null)
		{
			clientToolbar.removeNavigation(navButton);
		}
		panel = null;
	}

	private void connectToChannel()
	{
		String channel = YouTubeChannelName.normalize(config.channel());
		String apiKey = config.apiKey().trim();

		if (apiKey.isEmpty())
		{
			panel.setStatus("Set your YouTube API key in the plugin settings first", true);
			return;
		}

		panel.setStatus("Looking for a live stream on " + YouTubeChannelName.displayName(channel) + "...", false);

		Thread thread = new Thread(() ->
		{
			YouTubeApiClient.LiveVideoResult liveVideo = apiClient.resolveLiveVideoId(channel);
			if (panel == null)
			{
				return;
			}
			if (liveVideo.videoId == null)
			{
				panel.setStatus(liveVideo.notLiveReason, true);
				return;
			}

			String liveChatId = apiClient.resolveLiveChatId(apiKey, liveVideo.videoId);
			if (panel == null)
			{
				return;
			}
			if (liveChatId == null)
			{
				panel.setStatus("Found the stream, but couldn't read its chat - check your API key, or chat may be disabled", true);
				return;
			}

			currentLiveChatId = liveChatId;
			chatClient.connect(apiKey, liveChatId, channel);
		}, "youtube-channel-resolve");
		thread.setDaemon(true);
		thread.start();
	}

	private void startLogin()
	{
		panel.showWaitingForLogin();
		authService.startLogin(CLIENT_ID, CLIENT_SECRET, new YouTubeAuthService.LoginListener()
		{
			@Override
			public void onAuthorized(String accessToken, String refreshToken, String channelTitle)
			{
				configManager.setConfiguration(CONFIG_GROUP, "accessToken", accessToken);
				configManager.setConfiguration(CONFIG_GROUP, "refreshToken", refreshToken == null ? "" : refreshToken);
				configManager.setConfiguration(CONFIG_GROUP, "loggedInChannelTitle", channelTitle);
				if (panel != null)
				{
					panel.showLoggedIn(channelTitle);
				}
			}

			@Override
			public void onError(String message)
			{
				if (panel != null)
				{
					panel.showLoginError(message);
				}
			}
		});
	}

	private void restoreLoginState()
	{
		String accessToken = config.accessToken();
		if (accessToken.isEmpty())
		{
			panel.showLoginPrompt();
			return;
		}

		// Validating blocks on a network call - run it off the startUp() thread so plugin
		// startup itself never stalls waiting on Google.
		Thread thread = new Thread(() ->
		{
			String channelTitle = apiClient.fetchOwnChannelTitle(accessToken);
			String validAccessToken = accessToken;

			// Google's access tokens expire in about an hour - much shorter-lived than either
			// sibling plugin's tokens - so unlike Kick's plugin (which just forces a full
			// re-login on an invalid token), this is the expected common case on startup, not
			// an edge case: try the stored refresh token before giving up.
			if (channelTitle == null && !config.refreshToken().isEmpty())
			{
				String refreshed = authService.refreshAccessToken(CLIENT_ID, CLIENT_SECRET, config.refreshToken());
				if (refreshed != null)
				{
					validAccessToken = refreshed;
					channelTitle = apiClient.fetchOwnChannelTitle(refreshed);
				}
			}

			if (panel == null)
			{
				return;
			}
			if (channelTitle != null)
			{
				configManager.setConfiguration(CONFIG_GROUP, "accessToken", validAccessToken);
				configManager.setConfiguration(CONFIG_GROUP, "loggedInChannelTitle", channelTitle);
				panel.showLoggedIn(channelTitle);
			}
			else
			{
				clearLogin();
				panel.showLoginPrompt();
			}
		}, "youtube-token-validate");
		thread.setDaemon(true);
		thread.start();
	}

	private void clearLogin()
	{
		configManager.unsetConfiguration(CONFIG_GROUP, "accessToken");
		configManager.unsetConfiguration(CONFIG_GROUP, "refreshToken");
		configManager.unsetConfiguration(CONFIG_GROUP, "loggedInChannelTitle");
	}

	/**
	 * Sends a message via the official {@code liveChatMessages.insert} endpoint. Unlike the
	 * Kick plugin's deliberate no-local-echo choice (verified live against Kick's Pusher feed),
	 * whether a sent message echoes back over this plugin's own polling read is left
	 * unverified - build without local-echo first on the theory that a polled
	 * {@code liveChatMessages.list} naturally includes every message including your own, same
	 * as any other viewer would see it, but flag this as unconfirmed until checked against a
	 * real live stream (see README).
	 */
	private void sendMessage(String text)
	{
		String accessToken = config.accessToken();
		String liveChatId = currentLiveChatId;
		if (accessToken.isEmpty() || liveChatId == null || text == null || text.trim().isEmpty())
		{
			return;
		}

		Thread thread = new Thread(() ->
		{
			boolean ok = apiClient.sendMessage(accessToken, liveChatId, text.trim());
			if (!ok && !config.refreshToken().isEmpty())
			{
				// Access token likely expired mid-session - refresh once and retry before
				// giving up, rather than surfacing a failure the user would read as permanent.
				String refreshed = authService.refreshAccessToken(CLIENT_ID, CLIENT_SECRET, config.refreshToken());
				if (refreshed != null)
				{
					configManager.setConfiguration(CONFIG_GROUP, "accessToken", refreshed);
					ok = apiClient.sendMessage(refreshed, liveChatId, text.trim());
				}
			}

			if (!ok && panel != null)
			{
				panel.appendSystemMessage("Failed to send message");
			}
		}, "youtube-send-message");
		thread.setDaemon(true);
		thread.start();
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!CONFIG_GROUP.equals(event.getGroup()) || !"channel".equals(event.getKey()))
		{
			return;
		}

		String raw = config.channel();
		String normalized = YouTubeChannelName.normalize(raw);
		if (!normalized.equals(raw))
		{
			configManager.setConfiguration(CONFIG_GROUP, "channel", normalized);
			return;
		}

		if (panel != null)
		{
			panel.setChannel(normalized);
		}
	}

	@Override
	public void onConnected(String channel)
	{
		if (panel == null)
		{
			return;
		}
		panel.setConnected(true);
		panel.setStatus("Connected to " + YouTubeChannelName.displayName(channel), false);
		panel.appendSystemMessage("Connected to " + YouTubeChannelName.displayName(channel));
	}

	@Override
	public void onDisconnected(String reason)
	{
		if (panel == null)
		{
			return;
		}
		currentLiveChatId = null;
		panel.setConnected(false);
		panel.setStatus(reason, true);
	}

	@Override
	public void onMessage(YouTubeMessage message)
	{
		if (panel == null)
		{
			return;
		}
		panel.appendMessage(message, config.colorUsernames(), config.showTimestamps(), config.maxMessages());
	}
}
