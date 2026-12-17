package ru.skytranslate.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.skytranslate.core.config.Config;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Проверка выхода новой версии мода на GitHub (только предупреждение в чате; ничего не скачивает и не ставит).
 * Смотрим список релизов, включая предрелизы; выбираем самый новый по версии тега.
 */
public final class ModReleaseChecker {
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(8))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();

	public record Result(boolean updateAvailable, String latestVersion, String releaseUrl, String error) {
		public static Result none(String error) { return new Result(false, "", "", error == null ? "" : error); }
	}

	public Result check(Config cfg, String currentVersion) {
		try {
			String api = cfg != null && cfg.update != null && cfg.update.apiBase != null && !cfg.update.apiBase.isBlank()
					? cfg.update.apiBase.trim() : "https://api.github.com";
			while (api.endsWith("/")) api = api.substring(0, api.length() - 1);
			String repo = cfg != null && cfg.update != null && cfg.update.modRepo != null && !cfg.update.modRepo.isBlank()
					? cfg.update.modRepo.trim() : "ukimaka/SkyTranslate";
			String url = api + "/repos/" + repo + "/releases?per_page=20";
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
					.timeout(Duration.ofSeconds(10))
					.header("Accept", "application/vnd.github+json")
					.header("User-Agent", "SkyTranslate/" + (currentVersion == null ? "0" : currentVersion))
					.GET().build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() / 100 != 2) return Result.none("GitHub API: HTTP " + resp.statusCode());
			JsonArray arr = JsonParser.parseString(resp.body()).getAsJsonArray();
			String bestVersion = "";
			String bestUrl = "";
			for (JsonElement el : arr) {
				if (!el.isJsonObject()) continue;
				JsonObject o = el.getAsJsonObject();
				if (o.has("draft") && o.get("draft").getAsBoolean()) continue;
				String tag = o.has("tag_name") && !o.get("tag_name").isJsonNull() ? o.get("tag_name").getAsString() : "";
				if (tag.isBlank()) continue;
				String ver = VersionCompare.clean(tag);
				if (ver.isEmpty()) continue;
				String html = o.has("html_url") && !o.get("html_url").isJsonNull() ? o.get("html_url").getAsString() : "";
				if (html.isBlank()) html = "https://github.com/" + repo + "/releases/latest";
				if (bestVersion.isEmpty() || VersionCompare.compare(ver, bestVersion) > 0) {
					bestVersion = ver;
					bestUrl = html;
				}
			}
			if (bestVersion.isEmpty()) return Result.none("Релизов мода пока нет");
			if (VersionCompare.isNewer(bestVersion, currentVersion)) {
				return new Result(true, bestVersion, bestUrl, "");
			}
			return new Result(false, bestVersion, "", "");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Result.none("Проверка прервана");
		} catch (Exception e) {
			return Result.none(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
		}
	}
}
