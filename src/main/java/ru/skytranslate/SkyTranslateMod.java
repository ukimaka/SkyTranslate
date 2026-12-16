package ru.skytranslate;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.skytranslate.mc.SkyTranslateClient;

public final class SkyTranslateMod implements ClientModInitializer {
	public static final String MOD_ID = "skytranslate";
	public static final String VERSION = "0.1.0-alpha.1";
	public static final Logger LOGGER = LoggerFactory.getLogger("SkyTranslate");

	@Override
	public void onInitializeClient() {
		LOGGER.info("SkyTranslate {} initializing", VERSION);
		SkyTranslateClient.init();
	}
}
