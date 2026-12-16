package ru.skytranslate;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.skytranslate.mc.SkyTranslateClient;

public final class SkyTranslateMod implements ClientModInitializer {
	public static final String MOD_ID = "skytranslate";
	public static final String VERSION = net.fabricmc.loader.api.FabricLoader.getInstance()
			.getModContainer("skytranslate")
			.map(c -> c.getMetadata().getVersion().getFriendlyString())
			.orElse("dev");
	public static final Logger LOGGER = LoggerFactory.getLogger("SkyTranslate");

	@Override
	public void onInitializeClient() {
		LOGGER.info("SkyTranslate {} initializing", VERSION);
		SkyTranslateClient.init();
	}
}
