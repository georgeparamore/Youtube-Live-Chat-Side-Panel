package com.youtubesidepanel.youtube;

import java.awt.Color;

/**
 * A single parsed YouTube live chat message, ready for display. No emote/badge/Super Chat
 * sticker image rendering by design - see the plugin's README for why.
 * <p>
 * {@code color} is not YouTube data - the Live Streaming API's {@code liveChatMessages}
 * resource carries no per-author display color the way Twitch/Kick chat tags do, so this is
 * derived deterministically from the author's channel id (see
 * {@link YouTubeChatClient#colorForAuthor}) purely so usernames are visually distinct in the
 * feed.
 */
public class YouTubeMessage
{
	public final String authorName;
	public final String body;
	public final Color color;
	public final long receivedAtMillis;
	public final boolean isMembershipOrSuperChat;

	public YouTubeMessage(String authorName, String body, Color color, long receivedAtMillis,
		boolean isMembershipOrSuperChat)
	{
		this.authorName = authorName;
		this.body = body;
		this.color = color;
		this.receivedAtMillis = receivedAtMillis;
		this.isMembershipOrSuperChat = isMembershipOrSuperChat;
	}
}
