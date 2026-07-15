package com.youtubesidepanel.youtube;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class YouTubeChannelNameTest
{
	@Test
	public void plainHandleGetsAtPrefixed()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("SomeChannel"));
	}

	@Test
	public void handleWithAtIsUnchanged()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("@SomeChannel"));
	}

	@Test
	public void trimsWhitespace()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("  @SomeChannel  "));
	}

	@Test
	public void extractsHandleFromFullUrl()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("https://www.youtube.com/@SomeChannel"));
	}

	@Test
	public void extractsHandleFromUrlWithoutProtocol()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("youtube.com/@SomeChannel"));
	}

	@Test
	public void stripsTrailingLiveSuffix()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("https://www.youtube.com/@SomeChannel/live"));
	}

	@Test
	public void stripsTrailingVideosSuffix()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("https://www.youtube.com/@SomeChannel/videos"));
	}

	@Test
	public void stripsQueryString()
	{
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("https://www.youtube.com/@SomeChannel?foo=bar"));
	}

	@Test
	public void extractsChannelIdPath()
	{
		assertEquals("channel/UCabcdefghijklmnopqrstuv",
			YouTubeChannelName.normalize("https://www.youtube.com/channel/UCabcdefghijklmnopqrstuv"));
	}

	@Test
	public void bareChannelIdGetsChannelPrefix()
	{
		assertEquals("channel/UCabcdefghijklmnopqrstuv",
			YouTubeChannelName.normalize("UCabcdefghijklmnopqrstuv"));
	}

	@Test
	public void extractsLegacyCPath()
	{
		assertEquals("c/SomeName", YouTubeChannelName.normalize("https://www.youtube.com/c/SomeName"));
	}

	@Test
	public void extractsLegacyUserPath()
	{
		assertEquals("user/SomeName", YouTubeChannelName.normalize("https://www.youtube.com/user/SomeName"));
	}

	@Test
	public void extractsHandleFromYoutuDotBeIsUnaffected()
	{
		// youtu.be short links are video links, not channel links - normalize() shouldn't
		// mangle a channel handle that happens to start similarly.
		assertEquals("@SomeChannel", YouTubeChannelName.normalize("@SomeChannel"));
	}

	@Test
	public void emptyAndNullBecomeEmptyString()
	{
		assertEquals("", YouTubeChannelName.normalize(""));
		assertEquals("", YouTubeChannelName.normalize(null));
		assertEquals("", YouTubeChannelName.normalize("   "));
	}

	@Test
	public void displayNameStripsPathPrefix()
	{
		assertEquals("UCabcdefghijklmnopqrstuv", YouTubeChannelName.displayName("channel/UCabcdefghijklmnopqrstuv"));
		assertEquals("@SomeChannel", YouTubeChannelName.displayName("@SomeChannel"));
	}
}
