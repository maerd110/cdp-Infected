package com.cdp.infected;

import com.cdp.codpattern.app.backpack.service.BackpackNamespaceFilter;
import com.cdp.codpattern.compat.lrtactical.LrTacticalGatewayProvider;
import com.cdp.codpattern.compat.tacz.TaczGatewayProvider;
import com.cdp.codpattern.config.path.ConfigPath;
import com.cdp.codpattern.config.weaponfilter.WeaponFilterConfigRepository;
import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.builder.GunItemBuilder;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

record SurvivorLoadouts(List<ItemStack> primary, List<ItemStack> secondary, List<ItemStack> throwables, int ammoMultiple) {
    static SurvivorLoadouts load(MinecraftServer server) {
        var filter = WeaponFilterConfigRepository.loadOrCreate(ConfigPath.SERVER_FILTER.getPath(server));
        var primary = new ArrayList<ItemStack>();
        var secondary = new ArrayList<ItemStack>();
        for (var entry : TimelessAPI.getAllCommonGunIndex()) {
            var gun = entry.getValue();
            boolean isPrimary = allowed(filter.getPrimaryWeaponTabs(), gun.getType());
            boolean isSecondary = allowed(filter.getSecondaryWeaponTabs(), gun.getType());
            if (!isPrimary && !isSecondary) continue;
            var modes = gun.getGunData().getFireModeSet();
            if (modes.isEmpty()) continue;
            var stack = GunItemBuilder.create().setId(entry.getKey()).setFireMode(modes.get(0)).build();
            if (stack.isEmpty() || BackpackNamespaceFilter.isBlocked(filter, stack, entry.getKey())) continue;
            if (isPrimary) primary.add(stack);
            if (isSecondary) secondary.add(stack);
        }
        var tactical = LrTacticalGatewayProvider.gateway();
        List<ItemStack> throwables = filter.isThrowablesEnabled() ? tactical.fillThrowableCategory().stream()
                .filter(tactical::isThrowableStack).toList() : List.of();
        return new SurvivorLoadouts(primary, secondary, throwables,
                Math.max(0, Objects.requireNonNullElse(filter.getAmmunitionPerMagazineMultiple(), 6)));
    }

    private static boolean allowed(List<String> types, String type) {
        return types == null || types.isEmpty() || types.contains(type);
    }

    void equip(ServerPlayer player) {
        var random = player.getRandom();
        ItemStack main = pick(primary, random, ItemStack.EMPTY);
        ItemStack sidearm = pick(secondary, random, main);
        var guns = TaczGatewayProvider.gateway();
        guns.configureGunAmmo(main, ammoMultiple);
        guns.configureGunAmmo(sidearm, ammoMultiple);
        ItemStack first = pick(throwables, random, ItemStack.EMPTY);
        ItemStack second = pick(throwables, random, first);

        var inventory = player.getInventory();
        inventory.clearContent();
        ThrowableInventoryService.clearRuntime(player);
        inventory.setItem(0, main);
        inventory.setItem(1, sidearm);
        inventory.selected = 0;
        player.connection.send(new ClientboundSetCarriedItemPacket(0));
        ThrowableInventoryService.seedThrowableSlot(player, ThrowableInventoryService.SLOT_ONE, first);
        ThrowableInventoryService.seedThrowableSlot(player, ThrowableInventoryService.SLOT_TWO, second);
        player.inventoryMenu.broadcastChanges();
        player.inventoryMenu.slotsChanged(inventory);
        ThrowableInventoryService.sync(player);
    }

    private static ItemStack pick(List<ItemStack> pool, RandomSource random, ItemStack exclude) {
        if (pool.isEmpty()) return ItemStack.EMPTY;
        int index = random.nextInt(pool.size());
        if (pool.size() > 1 && ItemStack.isSameItemSameTags(pool.get(index), exclude)) {
            index = (index + 1 + random.nextInt(pool.size() - 1)) % pool.size();
        }
        return pool.get(index).copyWithCount(1);
    }
}
