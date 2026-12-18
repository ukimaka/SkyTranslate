package ru.skytranslate.mc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;
import ru.skytranslate.core.lore.ManualLore;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.text.TextNormalizer;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Регрессии ручного слоя тултипа без нейросети: статы, способности, стоимость, самоцветы
 * должны переводиться из базы, даже если llmEnabled=false; ошибки одной строки не срывают остальные.
 */
class TooltipManualTest {
	private static BaseData BASE;
	private static boolean bootstrapped = false;

	@BeforeAll
	static void setup() {
		if (!bootstrapped) {
			SharedConstants.tryDetectVersion();
			Bootstrap.bootStrap();
			bootstrapped = true;
		}
		BASE = BaseLoader.loadDirectory(Path.of("data_snapshot"));
	}

	private static void set(Object o, String name, Object v) throws Exception {
		Field f = o.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.set(o, v);
	}

	private static final class Harness implements AutoCloseable {
		final SkyTranslateClient client;
		final Config cfg;
		final TranslationService svc;
		final TranslationStore store;
		final List<Component> lines;
		final String hoverName;

		Harness(Path dir, boolean llmEnabled) throws Exception {
			this(dir, llmEnabled, "http://127.0.0.1:9");
		}

		Harness(Path dir, boolean llmEnabled, String baseUrl) throws Exception {
			Config cfg = new Config();
			cfg.llmEnabled = llmEnabled;
			cfg.safeMode = true;
			cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = baseUrl;
			cfg.providers.custom.model = "x";
			cfg.providers.custom.apiKey = "k";
			this.cfg = cfg;
			this.store = new TranslationStore(dir.resolve("skytranslate.db"), dir.resolve("native"));
			this.svc = new TranslationService(BASE, store, cfg, new LlmClient(cfg, () -> "k"));
			Constructor<SkyTranslateClient> ctor = SkyTranslateClient.class.getDeclaredConstructor(Path.class);
			ctor.setAccessible(true);
			Path game = dir.resolve("game");
			Files.createDirectories(game.resolve("config/skytranslate"));
			SkyTranslateClient client = ctor.newInstance(game);
			set(client, "config", cfg);
			set(client, "base", BASE);
			set(client, "store", store);
			set(client, "service", svc);
			set(client, "initialized", true);
			set(client, "testActive", true);
			this.client = client;
			Field inst = SkyTranslateClient.class.getDeclaredField("INSTANCE");
			inst.setAccessible(true);
			inst.set(null, client);

			JsonObject fixture;
			try (InputStream in = TooltipManualTest.class.getResourceAsStream("/tooltip_atomsplit.json")) {
				assertNotNull(in, "нет фикстуры tooltip_atomsplit.json");
				fixture = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
			}
			Component hover = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, fixture.get("name")).getOrThrow();
			this.hoverName = hover.getString();
			this.lines = new ArrayList<>();
			this.lines.add(hover);
			for (JsonElement el : fixture.getAsJsonArray("lore")) {
				this.lines.add(ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, el).getOrThrow());
			}
		}

		void run() {
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < lines.size(); i++) {
				keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(lines.get(i).getString())));
			}
			TooltipTranslator.translateLines(client, hoverName, lines, keys, "ATOMSPLIT_KATANA");
		}

		String text(int index) { return lines.get(index).getString(); }

		@Override
		public void close() {
			try { svc.close(); } catch (Throwable ignored) { }
			try { store.close(); } catch (Throwable ignored) { }
		}
	}

	@Test
	void manualBaseWorksWithoutNeural(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			h.run();
			// Статы из базы + Damage (базовая подпись), значения и цвета/иконки на месте.
			assertEquals("Урон: +325 (+20)", h.text(1), "Damage должен переводиться из базы/подписи без нейросети");
			assertEquals("Сила: +195 (+20) (+75)", h.text(2));
			assertEquals("Крит. урон: +170% (+50%)", h.text(3));
			assertEquals("Интеллект: +312 (+12)", h.text(4));
			assertEquals("Магическое везение: +20", h.text(5));
			assertTrue(h.text(6).startsWith("Самоцветы: "), "строка самоцветов: " + h.text(6));
			assertTrue(h.text(6).contains("\ue00d") && h.text(6).contains("\ue003"), "иконки самоцветов должны сохраниться");

			// Заголовок способности: имя из ability_names.csv + грамматика/клавиша, без нейросети.
			assertEquals("Способность: Крик души ПКМ", h.text(22), "Soulcry из базы должен переводиться без нейросети");
			assertEquals("Затраты эфира: 2", h.text(24));
			assertEquals("Затраты маны: 180\ue003", h.text(25));
			assertEquals("Перезарядка: 4 с", h.text(26));

			// Проза без ручной базы/кэша остаётся оригиналом (нейросеть выключена).
			assertEquals("Deal +300% damage to Endermen.", h.text(16));
			assertEquals("Fabled Bonus", h.text(28));
		}
	}

	@Test
	void abilityHeaderKeepsStyles(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			h.run();
			int idx = 22;
			assertEquals("Способность: Крик души ПКМ", h.text(idx));
			// «ПКМ» должно остаться жёлтым жирным (как RIGHT CLICK), а имя — золотым.
			String plain = h.text(idx);
			int pkm = plain.indexOf("ПКМ");
			assertTrue(pkm >= 0);
			boolean bold = false;
			int color = -1;
			for (ComponentTranslator.Run r : ComponentTranslator.flatten(h.lines.get(idx))) {
				if (r.text().contains("ПКМ")) {
					bold = r.style().isBold();
					color = r.style().getColor() == null ? -1 : r.style().getColor().getValue();
				}
			}
			assertTrue(bold, "ПКМ должно сохранить жирный стиль RIGHT CLICK");
			assertEquals(0xFFFF55, color, "ПКМ должно сохранить жёлтый цвет RIGHT CLICK");
		}
	}

	@Test
	void groupTogglesDisableManualLines(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			h.cfg.groups.itemStats = false;
			h.cfg.groups.abilities = false;
			h.run();
			assertEquals("Damage: +325 (+20)", h.text(1), "выключенные «Характеристики» отключают и ручные статы");
			assertEquals("Strength: +195 (+20) (+75)", h.text(2));
			assertTrue(h.text(6).startsWith("Gemstones: "), "выключенные «Характеристики» отключают и строку самоцветов");
			assertEquals("Ability: Soulcry RIGHT CLICK", h.text(22), "выключенные «Способности» отключают ручной заголовок");
			assertEquals("Soulflow Cost: 2", h.text(24));
			assertEquals("Mana Cost: 180\ue003", h.text(25));
			assertEquals("Cooldown: 4s", h.text(26));
		}
	}

	@Test
	void itemNameAndProseGoThroughServiceOnlyWhenEnabled(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			h.cfg.groups.itemNames = false;
			h.cfg.groups.abilities = false;
			h.cfg.groups.itemStats = false;
			h.run();
			assertEquals("Fabled Atomsplit Katana", h.text(0), "имя предмета не трогаем при выключенной группе");
			assertEquals("Ability: Soulcry RIGHT CLICK", h.text(22));
		}
	}

	@Test
	void mixedEnglishCostLineIsLeftForCacheOrNeural() {
		// «Cooldown: 2s (per Bloodfrenzy)» нельзя переводить наполовину — иначе получится
		// «Перезарядка: 2 с (per Bloodfrenzy)»; такая строка уходит в кэш/нейросеть целиком.
		assertNull(ManualLore.translate(BASE, "Cooldown: 2s (per Bloodfrenzy)", true));
		ManualLore.Result clean = ManualLore.translate(BASE, "Cooldown: 4s", true);
		assertNotNull(clean);
		assertEquals("Перезарядка: 4 с", clean.text());
	}

	@Test
	void itemNameRebuildPreservesRarityColorAndItalic() {
		// Ванильная подсказка выбранного предмета над хотбаром красит имя в цвет редкости и добавляет
		// курсив для CUSTOM_NAME; после перевода цвет/курсив должны сохраниться.
		Component original = Component.literal("Abiphone XIII Jade").withStyle(s -> s.withColor(ChatFormatting.AQUA).withItalic(true));
		Component translated = ComponentTranslator.rebuild(original, "Абифон XIII Джейд", false, null);
		assertNotNull(translated);
		assertEquals("Абифон XIII Джейд", translated.getString());
		boolean sawName = false;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(translated)) {
			if (r.text().contains("Абифон")) {
				sawName = true;
				assertNotNull(r.style().getColor(), "цвет редкости должен сохраниться");
				assertEquals(0x55FFFF, r.style().getColor().getValue(), "RARE/бирюзовый цвет как у оригинала");
				assertTrue(r.style().isItalic(), "курсив CUSTOM_NAME должен сохраниться");
			}
		}
		assertTrue(sawName, "в пересобранном компоненте должно быть русское имя");
	}

	@Test
	void tieredBonusIsTranslatedWithoutNeuralAtAnyPieceCount(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			List<Component> lines = new ArrayList<>(List.of(
					Component.literal("Glossy Mineral Chestplate"),
					Component.literal("Tiered Bonus: Glossy Mineralworks (0/4)"),
					Component.literal("Grants +150 Mining Spread on Ores and Blocks."),
					Component.literal("Tiered Bonus: Glossy Mineralworks (2/4)")));
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < lines.size(); i++) keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(lines.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Glossy Mineral Chestplate", lines, keys, null);
			assertEquals("Ступенчатый бонус: Глянцевые рудоделы (0/4)", lines.get(1).getString());
			assertEquals("Ступенчатый бонус: Глянцевые рудоделы (2/4)", lines.get(3).getString(), "число надетых частей сохраняется");
			// Незнакомая проза без нейросети остаётся оригиналом.
			assertEquals("Grants +150 Mining Spread on Ores and Blocks.", lines.get(2).getString());
		}
	}

	private static final Pattern PH = Pattern.compile("⟦[nkt]\\d+⟧");

	/** Локальный mock LLM: запоминает первый user-запрос и возвращает валидный JSON с плейсхолдерами. */
	private static HttpServer mockLlm(AtomicReference<String> firstUser, CountDownLatch first, AtomicInteger requests) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				if (firstUser.get() == null) firstUser.set(user);
				first.countDown();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (JsonElement el : u.getAsJsonArray("items")) {
					JsonObject item = el.getAsJsonObject();
					String id = item.get("id").getAsString();
					String text = item.get("text").getAsString();
					StringBuilder ph = new StringBuilder();
					Matcher m = PH.matcher(text);
					while (m.find()) { if (ph.length() > 0) ph.append(' '); ph.append(m.group()); }
					String out = "Перевод" + (ph.length() > 0 ? " " + ph : "");
					tr.addProperty(id, out);
				}
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject();
				msg.addProperty("role", "assistant");
				msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonObject ch = new JsonObject();
				ch.add("message", msg);
				JsonArray choices = new JsonArray();
				choices.add(ch);
				root.add("choices", choices);
				JsonObject usage = new JsonObject();
				usage.addProperty("prompt_tokens", 10);
				usage.addProperty("completion_tokens", 5);
				root.add("usage", usage);
				byte[] out = root.toString().getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) { t.printStackTrace(); }
		});
		server.start();
		return server;
	}

	@Test
	void abilityBulletBlockIsSentAsOneContextualUnit(@TempDir Path dir) throws Exception {
		AtomicReference<String> firstUser = new AtomicReference<>();
		CountDownLatch first = new CountDownLatch(1);
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = mockLlm(firstUser, first, requests);
		try (Harness h = new Harness(dir, true, "http://127.0.0.1:" + server.getAddress().getPort())) {
			h.lines.clear();
			h.lines.add(Component.literal("Testability Chestplate ZZZ"));
			h.lines.add(Component.literal("Full Set Bonus: Testability Aura (4/4)"));
			h.lines.add(Component.literal("⁍ +30% Strength"));
			h.lines.add(Component.literal("⁍ Multiply Intelligence by 1.25x"));
			h.lines.add(Component.literal("⁍ +200 Ferocity against Endermen"));
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < h.lines.size(); i++) keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(h.lines.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Testability Chestplate ZZZ", h.lines, keys, null);
			assertTrue(first.await(10, TimeUnit.SECONDS), "mock LLM должен получить запрос");
			JsonObject user = JsonParser.parseString(firstUser.get()).getAsJsonObject();
			List<JsonObject> items = new ArrayList<>();
			for (JsonElement el : user.getAsJsonArray("items")) items.add(el.getAsJsonObject());
			List<JsonObject> bullets = items.stream().filter(it -> it.get("text").getAsString().contains("Multiply")).toList();
			assertEquals(1, bullets.size(), "все пункты бонуса должны уйти одним элементом, а не по одному: " + items);
			String block = bullets.get(0).get("text").getAsString();
			assertEquals("ability", bullets.get(0).get("kind").getAsString());
			// Известные термины предпереводятся сразу в нужном падеже: +30% силы, +200 свирепости,
			// Multiply → винительный «интеллект»; все пункты — в одном элементе, чтобы модель видела контекст.
			assertTrue(block.contains("Multiply") && block.contains("интеллект") && block.contains("силы")
							&& block.contains("свирепости") && block.contains("\n"),
					"в одном запросе весь контекст списка и правильные падежи: " + block);
			assertTrue(items.stream().anyMatch(it -> it.get("text").getAsString().contains("Testability Aura")),
					"заголовок бонуса переводится отдельно: " + items);
			assertEquals(3, items.size(), "имя + заголовок + абзац пунктов: " + items);
		} finally {
			server.stop(0);
		}
	}

	@Test
	void modAddedEnchantmentLineIsTranslatedOutsideItemLore(@TempDir Path dir) throws Exception {
		AtomicReference<String> firstUser = new AtomicReference<>();
		CountDownLatch first = new CountDownLatch(1);
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = mockLlm(firstUser, first, requests);
		try (Harness h = new Harness(dir, true, "http://127.0.0.1:" + server.getAddress().getPort())) {
			h.lines.clear();
			h.lines.add(Component.literal("Fleet Gemstone Gauntlet"));
			// Строка из ItemLore (переводится как обычный lore-абзац).
			h.lines.add(Component.literal("Critical VI, Drain III, Efficiency V"));
			// Строка, добавленная SkyHanni enchant parsing: её нет в ItemLore, но это зачарования.
			h.lines.add(Component.literal("Flowstate III, Compact IX, Cleave V"));
			h.lines.add(Component.literal("LEGENDARY GAUNTLET"));
			Set<String> keys = new HashSet<>();
			// Ключи только для настоящего ItemLore; строка Flowstate… намеренно отсутствует.
			for (int i : new int[]{1, 3}) keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(h.lines.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Fleet Gemstone Gauntlet", h.lines, keys, "GEMSTONE_GAUNTLET");
			assertTrue(first.await(10, TimeUnit.SECONDS), "mock LLM должен получить запрос");
			JsonObject user = JsonParser.parseString(firstUser.get()).getAsJsonObject();
			List<JsonObject> items = new ArrayList<>();
			for (JsonElement el : user.getAsJsonArray("items")) items.add(el.getAsJsonObject());
			JsonObject flow = items.stream().filter(it -> it.get("text").getAsString().contains("Flowstate")).findFirst().orElse(null);
			assertNotNull(flow, "строка зачарований от другого мода должна попасть в перевод: " + items);
			assertEquals("enchantment", flow.get("kind").getAsString(), "зачарования переводятся коротким видом enchantment");
		} finally {
			server.stop(0);
		}
	}

	@Test
	void abilityDescriptionContextIncludesOriginalEnglishAbilityName(@TempDir Path dir) throws Exception {
		AtomicReference<String> firstUser = new AtomicReference<>();
		CountDownLatch first = new CountDownLatch(1);
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = mockLlm(firstUser, first, requests);
		try (Harness h = new Harness(dir, true, "http://127.0.0.1:" + server.getAddress().getPort())) {
			h.lines.clear();
			h.lines.add(Component.literal("Moody Grappleshot"));
			h.lines.add(Component.literal("Ability: Big Pull  RIGHT CLICK"));
			h.lines.add(Component.literal("Pulling a mob multiplies its damage taken by 2x and stops it from flying."));
			h.lines.add(Component.literal("EPIC"));
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < h.lines.size(); i++) keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(h.lines.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Moody Grappleshot", h.lines, keys, null);
			assertTrue(first.await(10, TimeUnit.SECONDS), "mock LLM должен получить запрос");
			JsonObject user = JsonParser.parseString(firstUser.get()).getAsJsonObject();
			String ctx = user.get("context").getAsString();
			assertTrue(ctx.contains("Сильное притяжение"), "контекст содержит перевод названия способности: " + ctx);
			assertTrue(ctx.contains("[оригинал: Ability: Big Pull"), "контекст содержит оригинальное английское название способности для согласования термина: " + ctx);
			// Описание способности уходит в нейросеть: его контекст должен помочь выбрать «Притяжение моба», а не «Тяга моба».
			assertTrue(user.getAsJsonArray("items").toString().contains("Pulling a mob"), "описание способности отправлено: " + user);
		} finally {
			server.stop(0);
		}
	}

	@Test
	void soulboundLineGetsExtraGapBeforeRarity(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			List<Component> lines = new ArrayList<>(List.of(
					Component.literal("Safari Belt"),
					Component.literal("This item can be reforged!"),
					Component.literal("* Soulbound *"),
					Component.literal("COMMON BELT")));
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < lines.size(); i++) keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(lines.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Safari Belt", lines, keys, null);
			assertEquals(5, lines.size(), "после soulbound должна появиться пустая строка");
			assertEquals("", lines.get(3).getString(), "пустая строка идёт между привязкой и редкостью");
			assertEquals("COMMON BELT", lines.get(4).getString(), "редкость остаётся после отступа");

			// Если пустая строка уже есть — вторую не добавляем.
			List<Component> already = new ArrayList<>(List.of(
					Component.literal("Safari Belt"),
					Component.literal("* Co-op Soulbound *"),
					Component.empty(),
					Component.literal("EPIC")));
			Set<String> keys2 = new HashSet<>();
			for (int i = 1; i < already.size(); i++) keys2.add(TextNormalizer.normalizeKey(TextNormalizer.clean(already.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Safari Belt", already, keys2, null);
			assertEquals(4, already.size(), "дублировать отступ не нужно");
		}
	}

	@Test
	void loadoutNamesAreNotTranslatedButStaticLabelsAre(@TempDir Path dir) throws Exception {
		try (Harness h = new Harness(dir, false)) {
			// Имитируем сохранённые переводы, которые не должны применяться к имени лоудаута.
			assertTrue(h.svc.saveUser(TranslationKind.ITEM_NAME, "Hunting", "Охота"));
			assertTrue(h.svc.saveUser(TranslationKind.ITEM_NAME, "Rename Loadout", "Переименовать комплект"));
			List<Component> icon = new ArrayList<>(List.of(
					Component.literal("Hunting"),
					Component.literal("Left-click to equip!"),
					Component.literal("HOTF: Heart of the Forest 2"),
					Component.literal("Selecting this loadout applies a 10m cooldown to swapping HOTF slots!")));
			Set<String> iconKeys = new HashSet<>();
			for (int i = 1; i < icon.size(); i++) iconKeys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(icon.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Hunting", icon, iconKeys, null);
			assertEquals("Hunting", icon.get(0).getString(), "имя лоудаута, заданное игроком, не переводится даже при наличии перевода в кэше");

			// Пункт «Rename Loadout» — статическая подпись, её переводим; имя после «Current Name:» — нет.
			List<Component> rename = new ArrayList<>(List.of(
					Component.literal("Rename Loadout"),
					Component.literal("Current Name: Hunting"),
					Component.literal("Click to rename!")));
			Set<String> renameKeys = new HashSet<>();
			for (int i = 1; i < rename.size(); i++) renameKeys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(rename.get(i).getString())));
			TooltipTranslator.translateLines(h.client, "Rename Loadout", rename, renameKeys, null);
			assertEquals("Переименовать комплект", rename.get(0).getString(), "статическое имя кнопки переводится");
			assertEquals("Текущее имя: Hunting", rename.get(1).getString(), "пользовательское имя в строке Current Name сохраняется");
		}
	}
	@Test
	void tooltipUsesStyleMarkupEndToEnd(@TempDir Path dir) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					String kind = it.get("kind").getAsString();
					String text = it.get("text").getAsString();
					String id = it.get("id").getAsString();
					if (kind.equals("item_name")) tr.addProperty(id, "Тестовое лассо");
					else if (text.contains("⟦n0⟧")) tr.addProperty(id,
							"⟦s0⟧Даёт ⟦/s0⟧⟦s1⟧⟦n0⟧\ue05b удачи охотника⟦/s1⟧⟦s2⟧ при поимке\n⟦/s2⟧⟦s3⟧лесных осколков ⟦/s3⟧⟦s4⟧этим лассо.⟦/s4⟧");
				}
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject();
				msg.addProperty("role", "assistant");
				msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonArray choices = new JsonArray();
				JsonObject ch = new JsonObject();
				ch.add("message", msg);
				choices.add(ch);
				root.add("choices", choices);
				JsonObject usage = new JsonObject();
				usage.addProperty("prompt_tokens", 10);
				usage.addProperty("completion_tokens", 5);
				root.add("usage", usage);
				byte[] out = root.toString().getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) { t.printStackTrace(); }
		});
		server.start();
		try (Harness h = new Harness(dir, true, "http://127.0.0.1:" + server.getAddress().getPort())) {
			CountDownLatch latch = new CountDownLatch(1);
			h.svc.setListener(ev -> { if (ev.kind() == TranslationKind.LORE_LINE) latch.countDown(); });
			h.lines.clear();
			h.lines.add(Component.literal("Test Lasso"));
			h.lines.add(Component.literal("§7Grants §d+5\ue05b Hunting Fortune §7on"));
			h.lines.add(Component.literal("§2Forest Shards §7caught with this Lasso."));
			Set<String> keys = new HashSet<>();
			for (int i = 1; i < h.lines.size(); i++) {
				keys.add(TextNormalizer.normalizeKey(TextNormalizer.clean(h.lines.get(i).getString())));
			}
			TooltipTranslator.translateLines(h.client, "Test Lasso", h.lines, keys, null);
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ LLM; lastError=" + h.svc.lastError());
			TooltipTranslator.translateLines(h.client, "Test Lasso", h.lines, keys, null);
			Component l0 = h.lines.get(1), l1 = h.lines.get(2);
			assertEquals("Даёт +5\ue05b удачи охотника при поимке", l0.getString());
			assertEquals("лесных осколков этим лассо.", l1.getString());
			assertEquals(0xAAAAAA, colorOfWord(l0, "при"));
			assertEquals(0x00AA00, colorOfWord(l1, "лесных"));
		} finally {
			server.stop(0);
		}
	}

	private static int colorOfWord(Component c, String word) {
		String plain = c.getString();
		int at = plain.indexOf(word);
		assertTrue(at >= 0, "нет " + word + " в " + plain);
		int pos = 0;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(c)) {
			if (at >= pos && at < pos + r.text().length()) return r.style().getColor().getValue();
			pos += r.text().length();
		}
		return -1;
	}
}
