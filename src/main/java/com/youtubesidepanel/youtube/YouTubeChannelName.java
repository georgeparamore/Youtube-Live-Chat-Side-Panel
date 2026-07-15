package com.youtubesidepanel.youtube;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes whatever gets typed or pasted into the "YouTube channel" config field into a
 * {@code youtube.com} path segment - so pasting a full channel URL straight from a browser's
 * address bar works exactly the same as typing a handle. Unlike Twitch/Kick's single flat
 * slug namespace, YouTube channels are addressed several different ways
 * ({@code @handle}, {@code /channel/UC...}, the legacy {@code /c/Name} and {@code /user/Name}
 * forms), so the normalized result keeps whichever form was given rather than collapsing them
 * all to one - {@link YouTubeApiClient#resolveLiveVideoId} appends {@code "/live"} directly to
 * this segment.
 */
public final class YouTubeChannelName
{
	private static final Pattern CHANNEL_ID = Pattern.compile("^UC[A-Za-z0-9_-]{20,}$");

	private YouTubeChannelName()
	{
	}

	/**
	 * Returns a {@code youtube.com}-relative path segment such as {@code "@SomeHandle"} or
	 * {@code "channel/UCxxxxxxxxxxxxxxxxxxxxxx"} with no leading/trailing slash - or an empty
	 * string if {@code raw} is blank.
	 */
	public static String normalize(String raw)
	{
		if (raw == null)
		{
			return "";
		}

		String value = raw.trim();
		if (value.isEmpty())
		{
			return "";
		}

		int host = value.toLowerCase(Locale.ROOT).indexOf("youtube.com/");
		if (host >= 0)
		{
			value = value.substring(host + "youtube.com/".length());
		}
		else if (value.toLowerCase(Locale.ROOT).startsWith("youtu.be/"))
		{
			value = value.substring("youtu.be/".length());
		}

		// Drop any query string/fragment, and a trailing "/live", "/videos", "/streams" etc -
		// whatever's left is the channel-identifying segment itself.
		value = value.split("[?#]", 2)[0];
		value = stripTrailingSlash(value);
		value = stripKnownSuffix(value, "/live");
		value = stripKnownSuffix(value, "/videos");
		value = stripKnownSuffix(value, "/streams");
		value = stripKnownSuffix(value, "/featured");
		value = stripTrailingSlash(value);

		if (value.isEmpty())
		{
			return "";
		}

		Matcher channelMatch = Pattern.compile("(?i)^channel/([A-Za-z0-9_-]+)$").matcher(value);
		if (channelMatch.matches())
		{
			return "channel/" + channelMatch.group(1);
		}

		Matcher cMatch = Pattern.compile("(?i)^c/([^/]+)$").matcher(value);
		if (cMatch.matches())
		{
			return "c/" + cMatch.group(1);
		}

		Matcher userMatch = Pattern.compile("(?i)^user/([^/]+)$").matcher(value);
		if (userMatch.matches())
		{
			return "user/" + userMatch.group(1);
		}

		if (value.startsWith("@"))
		{
			return value;
		}

		// A bare "UCxxxx..." id pasted with no "/channel/" prefix.
		if (CHANNEL_ID.matcher(value).matches())
		{
			return "channel/" + value;
		}

		// Anything else left over (a bare handle typed without its leading "@", e.g. "MrBeast")
		// - YouTube's modern primary identifier, so this is the safest default.
		return "@" + value;
	}

	/** For display purposes only - never used to build a URL. */
	public static String displayName(String normalized)
	{
		if (normalized == null || normalized.isEmpty())
		{
			return "";
		}
		if (normalized.startsWith("@"))
		{
			return normalized;
		}
		int slash = normalized.indexOf('/');
		return slash >= 0 ? normalized.substring(slash + 1) : normalized;
	}

	private static String stripTrailingSlash(String value)
	{
		while (value.endsWith("/"))
		{
			value = value.substring(0, value.length() - 1);
		}
		return value;
	}

	private static String stripKnownSuffix(String value, String suffix)
	{
		if (value.toLowerCase(Locale.ROOT).endsWith(suffix))
		{
			return value.substring(0, value.length() - suffix.length());
		}
		return value;
	}
}
