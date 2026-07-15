package com.youtubesidepanel.youtube;

/**
 * Callbacks fired by {@link YouTubeChatClient}. All callbacks arrive on the client's own
 * background polling thread, not the Swing EDT - implementations that touch UI must hop over
 * via SwingUtilities.invokeLater themselves.
 */
public interface YouTubeChatListener
{
	void onConnected(String channel);

	void onDisconnected(String reason);

	void onMessage(YouTubeMessage message);
}
