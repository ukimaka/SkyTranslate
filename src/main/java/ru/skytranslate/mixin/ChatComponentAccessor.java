package ru.skytranslate.mixin;

import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** Доступ к списку сообщений чата: замена перевода и Alt-hover поверх оригинала. */
@Mixin(ChatComponent.class)
public interface ChatComponentAccessor {
	@Accessor("allMessages")
	List<GuiMessage> skytranslate$allMessages();

	@Invoker("refreshTrimmedMessages")
	void skytranslate$refresh();
}
