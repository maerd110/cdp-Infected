package com.cdp.infected;

import com.cdp.codpattern.core.throwable.ThrowableInventoryService;
import com.phasetranscrystal.fpsmatch.core.FPSMCore;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Snowball;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.MissingMappingsEvent;
import net.minecraftforge.registries.RegistryObject;

import java.util.UUID;

@Mod.EventBusSubscriber(modid = InfectedMod.ID)
public final class InfectedGear {
    static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, InfectedMod.ID);
    private static final RegistryObject<Item> KNIFE = ITEMS.register("throwing_blade", ThrowingBlade::new);
    private static final String INFECTED_BLADE_TAG = "cdp_infected_blade";
    private static final float BLADE_SPEED = 1.9f * 1.6f;
    private static final AttributeModifier SPEED = new AttributeModifier(UUID.fromString("30b011bf-be54-48ce-9020-d0220abdaf4e"),
            "Infected sprint", .15, AttributeModifier.Operation.MULTIPLY_TOTAL);
    private static final AttributeModifier LAST_HEALTH = new AttributeModifier(UUID.fromString("9bb15c51-6418-411a-8c34-b532cce380ce"),
            "Final survivor", 8, AttributeModifier.Operation.ADDITION);

    private InfectedGear() {}

    /** Never remap an obsolete stack and its custom NBT to an item that can open a privileged session. */
    @SubscribeEvent
    public static void missingItems(MissingMappingsEvent event) {
        for (var entry : event.getMappings(Registries.ITEM, InfectedMod.ID)) {
            if (!"deployment_tool".equals(entry.getKey().getPath())) continue;
            entry.ignore();
            LogUtils.getLogger().warn("Removed {}. Old stacks disappear without conversion. "
                    + "Use the COD Pattern Map Deployment key or codpattern:map_deployment_tool instead.", entry.getKey());
        }
    }

    static void equip(InfectedMap map, ServerPlayer player) {
        clearLastStand(player);
        player.getInventory().clearContent();
        ThrowableInventoryService.clearRuntime(player, true);
        ItemStack melee = new ItemStack(Items.IRON_SWORD);
        melee.setHoverName(Component.translatable("item.cdp_infected.infected_blade"));
        melee.getOrCreateTag().putBoolean("Unbreakable", true);
        melee.getOrCreateTag().putBoolean(INFECTED_BLADE_TAG, true);
        player.getInventory().setItem(0, melee);
        player.getInventory().setItem(1, new ItemStack(KNIFE.get(), 2));
        player.getInventory().selected = 0;
        player.connection.send(new ClientboundSetCarriedItemPacket(0));
        player.containerMenu.broadcastChanges();
        addAttribute(map, player, Attributes.MOVEMENT_SPEED, SPEED);
    }

    static void lastStand(InfectedMap map, ServerPlayer player) {
        if (addAttribute(map, player, Attributes.MAX_HEALTH, LAST_HEALTH)) {
            float bonus = (float) LAST_HEALTH.getAmount();
            player.setHealth(Math.min(player.getMaxHealth(), player.getHealth() + bonus));
        }
    }

    static void clearLastStand(ServerPlayer player) {
        var attribute = player.getAttribute(Attributes.MAX_HEALTH);
        if (attribute == null || !attribute.hasModifier(LAST_HEALTH)) return;
        attribute.removeModifier(LAST_HEALTH);
        player.setHealth(Math.min(player.getHealth(), player.getMaxHealth()));
    }

    private static boolean addAttribute(InfectedMap map, ServerPlayer player, Attribute type, AttributeModifier modifier) {
        var attribute = player.getAttribute(type);
        if (attribute == null || attribute.hasModifier(modifier)) return false;
        map.termination().registerAttribute(player, ForgeRegistries.ATTRIBUTES.getKey(type).toString(), modifier);
        attribute.addTransientModifier(modifier);
        return true;
    }

    private static InfectedMap activeMap(ServerPlayer player) {
        if (!FPSMCore.initialized()) return null;
        var map = FPSMCore.getInstance().getMapByPlayerWithSpec(player).orElse(null);
        if (map instanceof InfectedMap infected && infected.side(player) == InfectedRules.Side.INFECTED
                && infected.match.canFight(player.getUUID())) return infected;
        return null;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void bladeDamage(LivingDamageEvent event) {
        var source = event.getSource();
        if (!source.is(DamageTypes.PLAYER_ATTACK) || !(source.getDirectEntity() instanceof ServerPlayer attacker)
                || !(event.getEntity() instanceof ServerPlayer victim)) return;
        var blade = attacker.getMainHandItem();
        var tag = blade.getTag();
        if (!blade.is(Items.IRON_SWORD) || tag == null || !tag.getBoolean(INFECTED_BLADE_TAG)) return;
        var map = activeMap(attacker);
        if (map == null || !map.match.isOrdinarySurvivor(victim)) return;

        // Apply the lethal amount after armor, resistance and absorption have reduced the hit.
        event.setAmount(Math.max(event.getAmount(), victim.getHealth()));
    }

    @SubscribeEvent
    public static void knifeImpact(ProjectileImpactEvent event) {
        if (!(event.getProjectile() instanceof Snowball blade) || blade.level().isClientSide
                || !blade.getItem().is(KNIFE.get())) return;
        if (event.getRayTraceResult() instanceof EntityHitResult hit && hit.getEntity() instanceof ServerPlayer victim
                && blade.getOwner() instanceof ServerPlayer owner) {
            var map = activeMap(owner);
            if (map != null && victim.serverLevel() == map.getServerLevel() && map.side(victim) == InfectedRules.Side.SURVIVORS)
                victim.hurt(victim.damageSources().thrown(blade, owner), 20);
        }
        blade.discard();
        event.setCanceled(true);
    }

    private static final class ThrowingBlade extends Item {
        ThrowingBlade() { super(new Properties().stacksTo(2)); }

        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            ItemStack stack = player.getItemInHand(hand);
            if (!level.isClientSide) {
                if (!(player instanceof ServerPlayer owner) || activeMap(owner) == null) return InteractionResultHolder.fail(stack);
                var blade = new Snowball(level, owner);
                blade.setItem(stack);
                blade.shootFromRotation(owner, owner.getXRot(), owner.getYRot(), 0, BLADE_SPEED, .35f);
                if (!level.addFreshEntity(blade)) return InteractionResultHolder.fail(stack);
                level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.SNOWBALL_THROW, SoundSource.PLAYERS, .4f, .75f);
                stack.shrink(1);
            }
            player.getCooldowns().addCooldown(this, 10);
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
    }
}
