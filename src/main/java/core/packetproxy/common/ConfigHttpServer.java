package packetproxy.common;

import fi.iki.elonen.NanoHTTPD;
import java.util.HashMap;

public class ConfigHttpServer extends NanoHTTPD {

	private final String allowedAccessToken;
	private final ConfigHttpUiActions uiActions;
	private final ConfigSettingsWriter settingsWriter;

	public ConfigHttpServer(String hostname, int port, String allowedAccessToken, ConfigHttpUiActions uiActions,
			ConfigSettingsWriter settingsWriter) {
		super(hostname, port);
		this.allowedAccessToken = allowedAccessToken;
		this.uiActions = uiActions;
		this.settingsWriter = settingsWriter;
	}

	@Override
	public Response serve(IHTTPSession session) {
		Method method = session.getMethod();
		String uri = session.getUri();
		String token = session.getHeaders().get("authorization");

		if (method.equals(Method.OPTIONS) && uri.equals("/config")) {

			Response res = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, MIME_HTML, null);
			res.addHeader("Access-Control-Allow-Origin", "*");
			res.addHeader("Access-Control-Allow-Headers", "Authorization,Content-Type");
			res.addHeader("Access-Control-Allow-Methods", "GET,POST,OPTIONS");
			res.addHeader("Access-Control-Allow-Private-Network", "true");
			res.addHeader("Access-Control-Max-Age", "86400");
			return res;
		}

		if (!allowedAccessToken.equals(token)) {

			return NanoHTTPD.newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_HTML, null);
		}

		if (method.equals(Method.GET) && uri.equals("/config")) {

			try {

				String json = new ConfigIO().getOptions();

				Response res = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, MIME_HTML, json);
				res.addHeader("Access-Control-Allow-Origin", "*");
				return res;

			} catch (Exception e) {

				return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_HTML, null);
			}
		}

		if (method.equals(Method.POST) && uri.equals("/config")) {

			try {

				// Check if dialog suppression is requested
				String suppressDialog = session.getHeaders().get("x-suppress-dialog");
				boolean showDialog = !"true".equals(suppressDialog);

				if (showDialog && !uiActions.confirmOverwriteConfig()) {

					return NanoHTTPD.newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_HTML, null);
				}

				HashMap<String, String> map = new HashMap<String, String>();
				session.parseBody(map);
				String json = map.get("postData");

				try {

					settingsWriter.applyFromJson(json);
				} catch (IllegalArgumentException e) {

					return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_HTML, null);
				}

				Response res = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json",
						"{\"status\": \"ok\"}");
				res.addHeader("Access-Control-Allow-Origin", "*");
				return res;

			} catch (Exception e) {

				return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_HTML, null);
			}
		}

		return NanoHTTPD.newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_HTML, null);
	}
}
