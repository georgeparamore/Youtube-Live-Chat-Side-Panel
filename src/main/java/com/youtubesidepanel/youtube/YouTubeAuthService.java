package com.youtubesidepanel.youtube;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Logs into Google using the OAuth 2.0 Authorization Code + PKCE flow for installed apps - a
 * short-lived local HTTP listener on {@code http://127.0.0.1:17954/callback} catches the
 * browser redirect after the user approves the login on Google's consent page, the same
 * loopback pattern the sibling Kick plugin's {@code KickAuthService} uses.
 * <p>
 * Google's own guidance for the "Desktop app" OAuth client type (and RFC 8252, which it cites)
 * is explicit that an installed app's client secret is "not treated as confidential" - unlike
 * a real server-side secret, it can't actually be kept secret once it ships inside an
 * open-source plugin's public source or a distributed jar, so Google's own installed-app flow
 * is designed around that assumption rather than pretending otherwise. This plugin's
 * {@code CLIENT_ID}/{@code CLIENT_SECRET} (see {@code YouTubeSidePanelPlugin}) are a real
 * Google Cloud OAuth "Desktop app" client's credentials for that reason - same tradeoff as
 * Kick's baked-in secret, just one Google itself explicitly sanctions for this exact client
 * type. See the README for the one-time Google Cloud setup this plugin's maintainer needs to
 * do to fill those constants in, and for the caveat that Google's consent screen may show an
 * "unverified app" warning (or cap logins to a fixed test-user list) until that OAuth client
 * completes Google's app verification review - unconfirmed whether that's actually required
 * for this plugin's scope until someone goes through Google Cloud Console's real flow.
 */
public class YouTubeAuthService
{
	private static final String AUTHORIZE_URL = "https://accounts.google.com/o/oauth2/v2/auth";
	private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
	// Lets the token both read (poll validation isn't needed here - reading uses an API key,
	// not this token) and post chat messages as the logged-in user.
	private static final String SCOPE = "https://www.googleapis.com/auth/youtube.force-ssl";
	private static final int CALLBACK_PORT = 17954;
	private static final String REDIRECT_URI = "http://127.0.0.1:" + CALLBACK_PORT;

	private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	private final Gson gson;
	private final AtomicBoolean cancelled = new AtomicBoolean(false);
	private volatile HttpServer activeServer;
	private volatile CallbackResult activeCallback;

	public interface LoginListener
	{
		void onAuthorized(String accessToken, String refreshToken, String channelTitle);

		/** Login failed, expired, or was rejected - never called after {@link #cancel()}. */
		void onError(String message);
	}

	/** {@code gson} should be RuneLite's shared, Guice-injected instance - never {@code new Gson()}. */
	public YouTubeAuthService(Gson gson)
	{
		this.gson = gson;
	}

	/**
	 * Starts a login attempt on a background thread: opens the system browser to Google's
	 * consent page and waits for the redirect. Only one attempt should be in flight at a time -
	 * call {@link #cancel()} first if a previous attempt is still waiting.
	 */
	public void startLogin(String clientId, String clientSecret, LoginListener listener)
	{
		cancelled.set(false);
		Thread thread = new Thread(() -> runLogin(clientId, clientSecret, listener), "youtube-oauth-pkce-flow");
		thread.setDaemon(true);
		thread.start();
	}

	public void cancel()
	{
		cancelled.set(true);
		HttpServer server = activeServer;
		if (server != null)
		{
			server.stop(0);
			activeServer = null;
		}
		CallbackResult callback = activeCallback;
		if (callback != null)
		{
			callback.complete();
			activeCallback = null;
		}
	}

	private void runLogin(String clientId, String clientSecret, LoginListener listener)
	{
		try
		{
			String state = randomUrlSafeString(24);
			String codeVerifier = randomUrlSafeString(64);
			String codeChallenge = pkceChallenge(codeVerifier);

			CallbackResult callback = awaitCallback(state);

			String authorizeUrl = AUTHORIZE_URL
				+ "?response_type=code"
				+ "&client_id=" + urlEncode(clientId)
				+ "&redirect_uri=" + urlEncode(REDIRECT_URI)
				+ "&scope=" + urlEncode(SCOPE)
				+ "&state=" + urlEncode(state)
				+ "&code_challenge=" + urlEncode(codeChallenge)
				+ "&code_challenge_method=S256"
				// access_type=offline + prompt=consent guarantee a refresh_token comes back -
				// Google otherwise only issues one on a user's very first consent ever.
				+ "&access_type=offline"
				+ "&prompt=consent";
			openInBrowser(authorizeUrl);

			String code = callback.await();
			if (cancelled.get())
			{
				return;
			}
			if (code == null)
			{
				listener.onError(callback.errorMessage != null ? callback.errorMessage : "Login was cancelled");
				return;
			}

			HttpResponse<String> tokenResponse = post(TOKEN_URL,
				"grant_type=authorization_code"
					+ "&code=" + urlEncode(code)
					+ "&client_id=" + urlEncode(clientId)
					+ "&client_secret=" + urlEncode(clientSecret)
					+ "&redirect_uri=" + urlEncode(REDIRECT_URI)
					+ "&code_verifier=" + urlEncode(codeVerifier));

			if (tokenResponse.statusCode() != 200)
			{
				listener.onError("Google rejected the login (HTTP " + tokenResponse.statusCode() + ")");
				return;
			}

			JsonObject token = gson.fromJson(tokenResponse.body(), JsonObject.class);
			String accessToken = token.get("access_token").getAsString();
			String refreshToken = token.has("refresh_token") ? token.get("refresh_token").getAsString() : null;

			String channelTitle = fetchChannelTitleOrError(accessToken, listener);
			if (channelTitle == null)
			{
				return;
			}

			listener.onAuthorized(accessToken, refreshToken, channelTitle);
		}
		catch (Exception e)
		{
			// Deliberately broad: this runs on its own background thread with no
			// uncaught-exception handler, so anything narrower risks the thread dying
			// silently on a response shaped differently than expected.
			if (!cancelled.get())
			{
				listener.onError("Login error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
			}
		}
	}

	private String fetchChannelTitleOrError(String accessToken, LoginListener listener)
	{
		String channelTitle = fetchChannelTitle(accessToken);
		if (channelTitle == null)
		{
			listener.onError("Logged in, but couldn't look up your channel - try again");
			return null;
		}
		return channelTitle;
	}

	/** Package-private so {@code YouTubeApiClient} isn't duplicated here - delegates to it. */
	String fetchChannelTitle(String accessToken)
	{
		return new YouTubeApiClient(gson).fetchOwnChannelTitle(accessToken);
	}

	/**
	 * Exchanges a stored refresh token for a fresh access token - Google's access tokens expire
	 * in about an hour, far shorter-lived than either sibling plugin's tokens, so this plugin
	 * (unlike Kick's, which only validates and otherwise forces a full re-login) actually needs
	 * to use its stored refresh token. Returns {@code null} on any failure, including a revoked
	 * refresh token, in which case the caller should fall back to a full login prompt.
	 */
	public String refreshAccessToken(String clientId, String clientSecret, String refreshToken)
	{
		try
		{
			HttpResponse<String> response = post(TOKEN_URL,
				"grant_type=refresh_token"
					+ "&refresh_token=" + urlEncode(refreshToken)
					+ "&client_id=" + urlEncode(clientId)
					+ "&client_secret=" + urlEncode(clientSecret));
			if (response.statusCode() != 200)
			{
				return null;
			}
			JsonObject token = gson.fromJson(response.body(), JsonObject.class);
			return token.has("access_token") ? token.get("access_token").getAsString() : null;
		}
		catch (Exception e)
		{
			return null;
		}
	}

	/**
	 * Starts a one-shot local HTTP server on {@link #REDIRECT_URI}'s port and returns a
	 * handle that blocks until Google redirects back to it (or the attempt is cancelled).
	 */
	private CallbackResult awaitCallback(String expectedState) throws IOException
	{
		CallbackResult result = new CallbackResult();
		activeCallback = result;
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", CALLBACK_PORT), 0);
		activeServer = server;

		server.createContext("/", exchange -> handleCallback(exchange, expectedState, result, server));
		server.setExecutor(null);
		server.start();
		return result;
	}

	private void handleCallback(HttpExchange exchange, String expectedState, CallbackResult result, HttpServer server)
		throws IOException
	{
		try
		{
			String query = exchange.getRequestURI().getQuery();
			String code = queryParam(query, "code");
			String state = queryParam(query, "state");
			String error = queryParam(query, "error");

			String responseHtml;
			if (error != null)
			{
				result.errorMessage = "Google login was denied";
				responseHtml = "<html><body>Login cancelled - you can close this tab.</body></html>";
			}
			else if (code == null || !java.util.Objects.equals(state, expectedState))
			{
				result.errorMessage = "Login response didn't match - try again";
				responseHtml = "<html><body>Something went wrong - you can close this tab and try again.</body></html>";
			}
			else
			{
				result.code = code;
				responseHtml = "<html><body>Logged in - you can close this tab and return to RuneLite.</body></html>";
			}

			byte[] bytes = responseHtml.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream body = exchange.getResponseBody())
			{
				body.write(bytes);
			}
		}
		finally
		{
			result.complete();
			server.stop(0);
			activeServer = null;
			activeCallback = null;
		}
	}

	private static String queryParam(String query, String key)
	{
		if (query == null)
		{
			return null;
		}
		for (String pair : query.split("&"))
		{
			int eq = pair.indexOf('=');
			if (eq > 0 && pair.substring(0, eq).equals(key))
			{
				return java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
			}
		}
		return null;
	}

	private void openInBrowser(String uri)
	{
		try
		{
			if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
			{
				Desktop.getDesktop().browse(URI.create(uri));
			}
		}
		catch (Exception ignored)
		{
			// Not fatal - nothing else to show since there's no in-panel code/link fallback.
		}
	}

	private HttpResponse<String> post(String url, String form) throws IOException, InterruptedException
	{
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(form))
			.build();
		return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String randomUrlSafeString(int numBytes)
	{
		byte[] bytes = new byte[numBytes];
		new SecureRandom().nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static String pkceChallenge(String codeVerifier) throws Exception
	{
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		byte[] hash = digest.digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
	}

	private static String urlEncode(String value)
	{
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	/**
	 * A one-shot handoff from the callback HTTP handler thread to the login thread waiting
	 * on it.
	 */
	private static final class CallbackResult
	{
		private volatile String code;
		private volatile String errorMessage;
		private final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);

		void complete()
		{
			latch.countDown();
		}

		/** Blocks until the callback fires. Returns the auth code, or {@code null} on failure. */
		String await() throws InterruptedException
		{
			latch.await();
			return code;
		}
	}
}
