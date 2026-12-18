package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AbilityNameConsistencyTest {
	private static final String CTX = "Hypixel SkyBlock item tooltip: Moody Grappleshot\n"
			+ "Другие строки предмета:\n"
			+ "Способность: Сильное притяжение ПКМ [оригинал: Ability: Big Pull RIGHT CLICK]\n"
			+ "EPIC";

	@Test
	void parsesAbilityNameWithOriginal() {
		List<AbilityNameConsistency.NamedAbility> abs = AbilityNameConsistency.parse(CTX);
		assertEquals(1, abs.size());
		assertTrue(abs.get(0).translated().startsWith("Сильное притяжение"), abs.toString());
		assertTrue(abs.get(0).enWords().contains("pull"), abs.toString());
		assertTrue(abs.get(0).ruPrefixes().contains("притя"), abs.toString());
	}

	@Test
	void flagsStatSubstitutionAndAcceptsAbilityRoot() {
		var abs = AbilityNameConsistency.parse(CTX);
		String src = "Pulling a mob multiplies its damage taken by 2x and stops it from flying.";
		assertNotNull(AbilityNameConsistency.conflict(abs, src, "Тяга моба умножает получаемый им урон в 2 раза и не даёт ему летать."),
				"«Тяга моба» — подмена термина способности статом Pull");
		assertNull(AbilityNameConsistency.conflict(abs, src, "Притяжение моба умножает получаемый им урон в 2 раза и не даёт ему летать."));
		// Однокоренной глагол «притянуть» в описании той же способности — не конфликт.
		assertNull(AbilityNameConsistency.conflict(abs,
				"Throw a hook to grab and pull blazes and certain other Airborne mobs.",
				"Метнуть крюк, чтобы схватить и притянуть к себе всполохов и некоторых других воздушных мобов."));
	}

	@Test
	void doesNotFlagOtherAbilitiesWithMatchingTerm() {
		String ctx = "Способность: Ускорение скорости добычи ПКМ [оригинал: Ability: Mining Speed Boost RIGHT CLICK]\n"
				+ "Способность: Сильное притяжение ПКМ [оригинал: Ability: Big Pull RIGHT CLICK]";
		var abs = AbilityNameConsistency.parse(ctx);
		assertEquals(2, abs.size());
		assertNull(AbilityNameConsistency.conflict(abs, "Grants +250%  Mining Speed for 15s.", "Даёт +250% скорости добычи на 15 с."));
		assertNull(AbilityNameConsistency.conflict(abs, "Increases  Mining Speed with part installed.", "Увеличивает скорость добычи при установке детали."));
	}
}
