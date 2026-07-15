package com.youtubesidepanel;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("youtubesidepanel")
public interface YouTubeSidePanelConfig extends Config
{
	@ConfigItem(
		keyName = "channel",
		name = "YouTube channel",
		description = "Enter the YouTube channel handle (e.g. @SomeChannel) or URL you want to connect to.",
		position = 1
	)
	default String channel()
	{
		return "";
	}

	@ConfigItem(
		keyName = "apiKey",
		name = "YouTube API key",
		description = "Your own YouTube Data API v3 key (free from Google Cloud Console). Required to read "
			+ "chat - see the plugin README for why this can't be a single key shared by every user of "
			+ "the plugin.",
		position = 2
	)
	default String apiKey()
	{
		return "";
	}

	@ConfigItem(
		keyName = "autoConnect",
		name = "Auto-connect on login",
		description = "Connect automatically when the client starts.",
		position = 3
	)
	default boolean autoConnect()
	{
		return false;
	}

	@ConfigItem(
		keyName = "colorUsernames",
		name = "Color usernames",
		description = "Show each chatter's name in a color generated from their channel.",
		position = 4
	)
	default boolean colorUsernames()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showTimestamps",
		name = "Show timestamps",
		description = "Show the time each message arrived.",
		position = 5
	)
	default boolean showTimestamps()
	{
		return true;
	}

	@ConfigItem(
		keyName = "maxMessages",
		name = "Message history",
		description = "How many messages to keep before older ones scroll off.",
		position = 6
	)
	default int maxMessages()
	{
		return 200;
	}

	// --- Internal state below, not shown in the settings UI. Written directly via
	// ConfigManager.setConfiguration() rather than through this interface. ---

	@ConfigItem(keyName = "accessToken", name = "", description = "", hidden = true)
	default String accessToken()
	{
		return "";
	}

	@ConfigItem(keyName = "refreshToken", name = "", description = "", hidden = true)
	default String refreshToken()
	{
		return "";
	}

	@ConfigItem(keyName = "loggedInChannelTitle", name = "", description = "", hidden = true)
	default String loggedInChannelTitle()
	{
		return "";
	}
}
